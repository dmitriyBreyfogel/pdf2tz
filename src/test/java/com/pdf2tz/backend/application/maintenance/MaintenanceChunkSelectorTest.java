package com.pdf2tz.backend.application.maintenance;

import com.pdf2tz.backend.application.pdf.model.chunk.DocumentChunk;
import com.pdf2tz.backend.application.pdf.model.document.PageRange;
import com.pdf2tz.backend.application.pdf.model.structure.SectionHeading;
import com.pdf2tz.backend.application.pdf.model.structure.SectionPath;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MaintenanceChunkSelectorTest {
    @Test
    void retainsSemanticCandidateWhenNoLanguageSpecificRuleMatches() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of(2));
        List<DocumentChunk> selected = selector.select(List.of(
                chunk(1, "Device manual"),
                chunk(2, "任意语言的维护说明")
        ));

        assertEquals(List.of(1, 2), selected.stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void rejectsSemanticCandidateFromSafetySection() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> chunks.stream()
                .filter(chunk -> chunk.chunkNumber() == 2)
                .map(DocumentChunk::chunkNumber).collect(java.util.stream.Collectors.toSet()));
        DocumentChunk safety = new DocumentChunk(2, new SectionPath(List.of(new com.pdf2tz.backend.application.pdf.model.structure.SectionHeading(1, "Safety instructions", 2))), PageRange.single(2), "Inspect before use", 10);

        assertEquals(List.of(), selector.select(List.of(chunk(1, "Device manual"), safety)).stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void sendsOnlyUnmatchedNonExcludedChunksToSemanticSearch() {
        AtomicReference<List<Integer>> searched = new AtomicReference<>();
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> {
            searched.set(chunks.stream().map(DocumentChunk::chunkNumber).toList());
            return Set.of(3);
        });
        DocumentChunk safety = withPath(4, List.of(new SectionHeading(1, "Safety instructions", 4)),
                "General safety information");

        selector.select(List.of(chunk(1, "Device manual"), chunk(2, "Replace the filter every year"),
                chunk(3, "多语言で記載された保守手順"), safety));

        assertEquals(List.of(1, 3), searched.get());
    }

    @Test
    void retainsRootLevelLampReplacementWithoutStatedFrequency() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());

        assertEquals(List.of(1, 2), selector.select(List.of(
                chunk(1, "XENON NOVA instruction manual"),
                chunk(2, "Instandhaltung Maintenance Mantenimiento. Lamp replacement. Carefully remove the xenon lamp.")
        )).stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void retainsAnnualInspectionAndFollowingProcedureChunk() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());
        List<DocumentChunk> chunks = List.of(
                chunk(1, "Device manual"),
                new DocumentChunk(2, SectionPath.root(), new PageRange(41, 45),
                        "The unit should be inspected and functionally checked once a year.", 20),
                new DocumentChunk(3, SectionPath.root(), new PageRange(45, 49),
                        "Mechanical inspection. Clean the power cord with a damp cloth.", 20)
        );

        assertEquals(List.of(1, 2, 3), selector.select(chunks).stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void retainsBothSidesOfProcedureSplitWithoutFollowingPartsList() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());
        List<DocumentChunk> chunks = List.of(
                new DocumentChunk(1, SectionPath.root(), PageRange.single(8), "Device manual.\nReplacement Procedures\nValleylab", 20),
                new DocumentChunk(2, SectionPath.root(), PageRange.single(8), "Argon tank replacement. Inspect and replace every year.\nWarning\nUse", 20),
                new DocumentChunk(3, SectionPath.root(), PageRange.single(8), "only approved gas.\nStep 1 – Remove the gas tank.\nStep 2 – Replace the gas tank.", 20),
                new DocumentChunk(4, SectionPath.root(), PageRange.single(8), "123 456\nSpare parts catalogue", 20)
        );

        assertEquals(List.of(1, 2, 3), selector.select(chunks).stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void doesNotExpandUnrelatedSplitNearMaintenanceChunk() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());
        List<DocumentChunk> chunks = List.of(
                new DocumentChunk(1, SectionPath.root(), PageRange.single(8),
                        "Inspect the device every year.\n" + "Technical specifications. ".repeat(50) + "\nValleylab", 20),
                new DocumentChunk(2, SectionPath.root(), PageRange.single(8), "Argon gas supply description and electrical characteristics.", 20)
        );

        assertEquals(List.of(1), selector.select(chunks).stream().map(DocumentChunk::chunkNumber).toList());
    }

    @Test
    void doesNotTreatCatalogueUseAsMaintenanceEvidence() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());

        assertEquals(List.of(), selector.select(List.of(chunk(1,
                "Product catalogue. The tip can be replaced during surgery when another tip is needed."))));
    }

    @Test
    void excludesTechnicalDataSectionWithIncidentalInspectionTerms() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());
        DocumentChunk specifications = withPath(2,
                List.of(new SectionHeading(1, "Technical specifications", 2)),
                "Inspect signal levels once a year in this example.");

        assertEquals(List.of(), selector.select(List.of(chunk(1, "Device manual"), specifications)));
    }

    @Test
    void retainsEveryChildChunkOfPositiveMaintenanceSection() {
        MaintenanceChunkSelector selector = new MaintenanceChunkSelector(chunks -> Set.of());
        SectionHeading maintenance = new SectionHeading(1, "Technical maintenance", 2);
        List<DocumentChunk> chunks = List.of(
                chunk(1, "Device manual"),
                withPath(2, List.of(maintenance), "Perform inspection every year"),
                withPath(3, List.of(maintenance, new SectionHeading(2, "Replacement materials", 3)), "Use approved wipes"),
                withPath(4, List.of(new SectionHeading(1, "Operation", 4)), "Start the device")
        );

        assertEquals(List.of(1, 2, 3), selector.select(chunks).stream().map(DocumentChunk::chunkNumber).toList());
    }

    private DocumentChunk chunk(int number, String content) {
        return new DocumentChunk(number, SectionPath.root(), PageRange.single(number), content, 10);
    }

    private DocumentChunk withPath(int number, List<SectionHeading> headings, String content) {
        return new DocumentChunk(number, new SectionPath(headings), PageRange.single(number), content, 10);
    }
}
