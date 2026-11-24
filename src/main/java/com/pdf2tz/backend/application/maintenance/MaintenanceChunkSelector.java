package com.pdf2tz.backend.application.maintenance;

import com.pdf2tz.backend.application.pdf.model.chunk.DocumentChunk;
import com.pdf2tz.backend.application.pdf.model.structure.SectionHeading;
import org.springframework.stereotype.Component;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Selects maintenance evidence from structural headings and document content. */
@Component
public class MaintenanceChunkSelector {
    private final ChunkSemanticSearch semanticSearch;
    private static final List<String> MAINTENANCE = List.of("профилактическ", "техническое обслуживание", "техобслужив", "очистк", "дезинфек", "обработк", "maintenance", "cleaning", "disinfection", "preventive maintenance", "service intervals", "wartung", "reinig", "desinfiz", "sterilisation");
    private static final List<String> CONSUMABLES = List.of("расходн", "принадлежност", "аксессуар", "consumable", "supplies", "verbrauchsmaterial");
    private static final List<String> NEGATIVE = List.of("содержание", "безопасност", "предупрежден", "эксплуатац", "установк", "описание", "введение", "технические данные", "safety", "safe handling", "s a fe", "operating", "introduction", "introducing", "overview", "technical data", "technical specifications", "einführung", "übersicht");
    private static final List<String> SERVICE_ACTIONS = List.of("очист", "очищ", "дезинф", "стерилиз", "обработ", "провер", "замен", "смаз", "калибр", "inspect", "clean", "disinfect", "steriliz", "replace", "calibrat", "reinig", "desinfiz");
    private static final List<String> CARE_ACTIONS = List.of("очист", "очищ", "дезинф", "стерилиз", "обработ", "clean", "disinfect", "steriliz", "reinig", "desinfiz");
    private static final List<String> DIRECT_MAINTENANCE = List.of("техническое обслуживание", "техобслужив", "preventive maintenance", "technical maintenance", "service interval", "instandhaltung");
    private static final List<String> NEGATED_MAINTENANCE = List.of("не требует технического обслуживания", "no maintenance", "maintenance-free");
    /** A small edge sample catches split procedures without ranking the entire neighboring chapter. */
    private static final int BOUNDARY_CONTEXT_CHARS = 800;

    public MaintenanceChunkSelector(ChunkSemanticSearch semanticSearch) {
        this.semanticSearch = semanticSearch;
    }

    public List<DocumentChunk> select(List<DocumentChunk> chunks) {
        List<DocumentChunk> ranked = chunks.stream().filter(c -> score(c) > 0)
                .sorted(Comparator.comparingInt(this::score).reversed().thenComparingInt(DocumentChunk::chunkNumber)).toList();
        List<DocumentChunk> remaining = chunks.stream().filter(chunk -> !excluded(chunk) && score(chunk) == 0).toList();
        var relevantNumbers = new LinkedHashSet<Integer>(semanticSearch.findRelevantChunkNumbers(remaining));
        var numbers = new LinkedHashSet<Integer>(relevantNumbers);
        if (ranked.isEmpty() && numbers.isEmpty()) return List.of();
        ranked.forEach(chunk -> numbers.add(chunk.chunkNumber()));
        expandMaintenanceSections(chunks, numbers);
        expandFollowingProcedureChunks(chunks, numbers);
        expandSplitContinuations(chunks, numbers);
        if (!chunks.isEmpty() && !isContents(chunks.get(0))) numbers.add(1); // паспортные данные изделия
        return chunks.stream().filter(c -> numbers.contains(c.chunkNumber())).toList();
    }

    /** A token limit can cut a sentence or heading between adjacent root-level chunks. */
    private void expandSplitContinuations(List<DocumentChunk> chunks, LinkedHashSet<Integer> numbers) {
        Set<Integer> frontier = Set.copyOf(numbers);
        // One bridge chunk can separate a selected procedure from its heading or final steps.
        for (int step = 0; step < 2 && !frontier.isEmpty(); step++) {
            var additions = new LinkedHashSet<Integer>();
            for (int index = 0; index < chunks.size() - 1; index++) {
                DocumentChunk current = chunks.get(index);
                DocumentChunk next = chunks.get(index + 1);
                if (!isSplitContinuation(current, next)) continue;
                if (frontier.contains(current.chunkNumber()) && !excluded(next)
                        && hasServiceActionNearStart(next)) additions.add(next.chunkNumber());
                if (frontier.contains(next.chunkNumber()) && !excluded(current)
                        && hasServiceActionNearEnd(current)) additions.add(current.chunkNumber());
            }
            additions.removeAll(numbers);
            numbers.addAll(additions);
            frontier = additions;
        }
    }

    private boolean isSplitContinuation(DocumentChunk current, DocumentChunk next) {
        if (!current.sectionPath().headings().isEmpty() || !next.sectionPath().headings().isEmpty()
                || current.pageRange().endPageNumber() < next.pageRange().startPageNumber()) return false;
        String tail = current.content().stripTrailing();
        String head = next.content().stripLeading();
        if (tail.isEmpty() || head.isEmpty() || ".!?。！？".indexOf(tail.charAt(tail.length() - 1)) >= 0) return false;
        int first = head.codePointAt(0);
        String lastLine = tail.substring(tail.lastIndexOf('\n') + 1).strip();
        boolean shortTrailingLine = lastLine.split("\\s+").length <= 4;
        return Character.isLowerCase(first) || ".,;:)-".indexOf(first) >= 0
                || Character.isLetter(first) && !Character.isUpperCase(first)
                || shortTrailingLine && Character.isUpperCase(first);
    }

    private boolean hasServiceActionNearStart(DocumentChunk chunk) {
        String content = chunk.content();
        return any(content.substring(0, Math.min(content.length(), BOUNDARY_CONTEXT_CHARS))
                .toLowerCase(Locale.ROOT), SERVICE_ACTIONS);
    }

    private boolean hasServiceActionNearEnd(DocumentChunk chunk) {
        String content = chunk.content();
        return any(content.substring(Math.max(0, content.length() - BOUNDARY_CONTEXT_CHARS))
                .toLowerCase(Locale.ROOT), SERVICE_ACTIONS);
    }

    /** Retain the next part of a root-level procedure split across a page boundary. */
    private void expandFollowingProcedureChunks(List<DocumentChunk> chunks, LinkedHashSet<Integer> numbers) {
        var seeds = new LinkedHashSet<>(numbers);
        for (int index = 0; index < chunks.size() - 1; index++) {
            DocumentChunk current = chunks.get(index);
            DocumentChunk next = chunks.get(index + 1);
            if (seeds.contains(current.chunkNumber())
                    && current.sectionPath().headings().isEmpty()
                    && next.sectionPath().headings().isEmpty()
                    && current.pageRange().endPageNumber() >= next.pageRange().startPageNumber()
                    && !excluded(next)
                    && any(next.content().toLowerCase(Locale.ROOT), SERVICE_ACTIONS)) {
                numbers.add(next.chunkNumber());
            }
        }
    }

    /**
     * A work table often starts in one chunk and continues in child sections whose headings do not
     * themselves repeat "maintenance". Retaining the complete positive section avoids cutting off
     * frequencies, exceptions and consumables at a chunk boundary.
     */
    private void expandMaintenanceSections(List<DocumentChunk> chunks, LinkedHashSet<Integer> numbers) {
        List<List<SectionHeading>> scopes = chunks.stream()
                .filter(chunk -> numbers.contains(chunk.chunkNumber()))
                .map(this::maintenanceScope)
                .filter(scope -> !scope.isEmpty())
                .distinct()
                .toList();
        chunks.stream().filter(chunk -> scopes.stream().anyMatch(scope -> belongsToScope(chunk, scope)))
                .filter(chunk -> !excluded(chunk)).map(DocumentChunk::chunkNumber).forEach(numbers::add);
    }

    private List<SectionHeading> maintenanceScope(DocumentChunk chunk) {
        List<SectionHeading> path = chunk.sectionPath().headings();
        for (int index = path.size() - 1; index >= 0; index--) {
            String heading = path.get(index).text().toLowerCase(Locale.ROOT);
            if (matches(heading, MAINTENANCE) + matches(heading, CONSUMABLES) > 0) {
                return path.subList(0, index + 1);
            }
        }
        return List.of();
    }

    private boolean belongsToScope(DocumentChunk chunk, List<SectionHeading> scope) {
        List<SectionHeading> headings = chunk.sectionPath().headings();
        return headings.size() >= scope.size() && headings.subList(0, scope.size()).equals(scope);
    }
    private int score(DocumentChunk chunk) {
        String headings = headings(chunk), content = chunk.content().toLowerCase(Locale.ROOT);
        if (excluded(chunk)) return -1000;
        int consumableHeadings = matches(headings, CONSUMABLES);
        int headingSignals = matches(headings, MAINTENANCE) + consumableHeadings;

        int score = matches(headings, MAINTENANCE) * 100 + matches(headings, CONSUMABLES) * 70;
        boolean directMaintenance = any(content, DIRECT_MAINTENANCE);
        boolean serviceAction = any(content, SERVICE_ACTIONS);
        boolean careAction = any(content, CARE_ACTIONS);
        boolean frequency = containsFrequency(content);
        boolean strongContent = directMaintenance && serviceAction
                || serviceAction && frequency
                || careAction && headingSignals > 0;
        if (headingSignals == 0 && !strongContent) return 0;
        if (directMaintenance && serviceAction) score += 45;
        if (serviceAction && frequency) score += 35;
        if (careAction && headingSignals > 0) score += 35;
        return score;
    }
    private int matches(String text, List<String> terms) { return (int) terms.stream().filter(text::contains).count(); }
    private boolean any(String text, List<String> terms) { return terms.stream().anyMatch(text::contains); }
    private boolean containsFrequency(String content) {
        return content.matches("(?s).*\\b(?:ежеднев\\p{L}*|еженедел\\p{L}*|ежемесяч\\p{L}*|ежегод\\p{L}*|кажд\\p{L}*|(?:час|месяц|год)\\p{L}*|weekly|monthly|annual(?:ly)?|every|once\\s+(?:a|per)\\s+year)\\b.*");
    }
    private boolean isContents(DocumentChunk chunk) {
        String headings = headings(chunk);
        String content = chunk.content().toLowerCase(Locale.ROOT);
        return content.contains("содержание") || headings.contains("содержание") || content.matches("(?s).*(?:\\.\\s*){6,}.*");
    }
    private boolean excluded(DocumentChunk chunk) {
        return isContents(chunk) || excludedByHeadingContext(chunk)
                || any(chunk.content().toLowerCase(Locale.ROOT), NEGATED_MAINTENANCE);
    }
    private boolean excludedByHeadingContext(DocumentChunk chunk) {
        List<String> headings = chunk.sectionPath().headings().stream()
                .map(heading -> heading.text().toLowerCase(Locale.ROOT)).toList();
        int lastNegative = -1;
        for (int index = 0; index < headings.size(); index++) {
            if (any(headings.get(index), NEGATIVE)) lastNegative = index;
        }
        return lastNegative >= 0 && headings.subList(lastNegative + 1, headings.size()).stream()
                .noneMatch(heading -> matches(heading, MAINTENANCE) > 0);
    }
    private String headings(DocumentChunk chunk) { return chunk.sectionPath().headings().stream().map(h -> h.text().toLowerCase(Locale.ROOT)).reduce("", (a, b) -> a + " " + b); }
}
