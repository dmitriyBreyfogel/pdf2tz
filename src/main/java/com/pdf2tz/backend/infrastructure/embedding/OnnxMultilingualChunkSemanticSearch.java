package com.pdf2tz.backend.infrastructure.embedding;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.pdf2tz.backend.application.maintenance.ChunkSemanticSearch;
import com.pdf2tz.backend.application.pdf.model.chunk.DocumentChunk;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.LongBuffer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Local, pinned BGE-M3 semantic retrieval. No document data is sent outside the server. */
@Component
@ConditionalOnProperty(prefix = "pdf2tz.embeddings", name = "enabled", havingValue = "true")
public class OnnxMultilingualChunkSemanticSearch implements ChunkSemanticSearch {
    private static final int WINDOW_TOKENS = 256;
    private static final int WINDOW_OVERLAP_TOKENS = 32;
    private static final List<String> QUERIES = List.of(
            "medical device technical maintenance periodic inspection preventive service",
            "medical device cleaning disinfection sterilization maintenance procedure",
            "medical device periodic maintenance schedule inspection replacement calibration"
    );
    private static final List<String> CONTRAST_QUERIES = List.of(
            "medical device overview introduction intended use technical specifications",
            "medical device safety warnings hazards contraindications emergency",
            "medical device installation operation troubleshooting error codes",
            "medical device ordering accessories disposable sets replacement components"
    );

    private final EmbeddingProperties properties;
    private final OrtSession session;
    private final HuggingFaceTokenizer tokenizer;
    private final List<float[]> queryVectors;
    private final List<float[]> contrastQueryVectors;

    public OnnxMultilingualChunkSemanticSearch(EmbeddingProperties properties) {
        this.properties = properties;
        Path modelDirectory = Path.of(properties.modelPath()).toAbsolutePath().normalize();
        requireModelFiles(modelDirectory);
        try {
            this.tokenizer = HuggingFaceTokenizer.newInstance(modelDirectory, Map.of(
                    "truncation", "longest_first",
                    "maxLength", Integer.toString(WINDOW_TOKENS),
                    "stride", Integer.toString(WINDOW_OVERLAP_TOKENS),
                    "withOverflowingTokens", "true"
            ));
            this.session = OrtEnvironment.getEnvironment().createSession(modelDirectory.resolve("model.onnx").toString(), new OrtSession.SessionOptions());
            this.queryVectors = embedBatch(QUERIES);
            this.contrastQueryVectors = embedBatch(CONTRAST_QUERIES);
        } catch (OrtException | IOException exception) {
            throw new IllegalStateException("Не удалось загрузить локальную embedding-модель из " + modelDirectory, exception);
        }
    }

    @Override
    public Set<Integer> findRelevantChunkNumbers(List<DocumentChunk> chunks) {
        if (chunks.isEmpty()) {
            return Set.of();
        }
        List<Window> windows = new ArrayList<>();
        for (DocumentChunk chunk : chunks) {
            Encoding encoding = tokenizer.encode(chunk.content());
            windows.add(new Window(chunk.chunkNumber(), encoding));
            for (Encoding overflow : encoding.getOverflowing()) {
                windows.add(new Window(chunk.chunkNumber(), overflow));
            }
        }
        Map<Integer, Double> similarities = new HashMap<>();
        for (int offset = 0; offset < windows.size(); offset += properties.batchSize()) {
            List<Window> batch = windows.subList(offset, Math.min(offset + properties.batchSize(), windows.size()));
            List<float[]> vectors = embedEncodings(batch.stream().map(Window::encoding).toArray(Encoding[]::new));
            for (int index = 0; index < batch.size(); index++) {
                float[] vector = vectors.get(index);
                double similarity = queryVectors.stream().mapToDouble(query -> cosine(query, vector)).max().orElse(0);
                double contrast = contrastQueryVectors.stream().mapToDouble(query -> cosine(query, vector)).max().orElse(0);
                if (similarity >= properties.similarityThreshold() && similarity - contrast >= properties.contrastMargin()) {
                    similarities.merge(batch.get(index).chunkNumber(), similarity, Math::max);
                }
            }
        }
        return similarities.entrySet().stream().map(entry -> new ScoredChunk(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingDouble(ScoredChunk::similarity).reversed())
                .limit(properties.maxCandidates()).map(ScoredChunk::chunkNumber).collect(Collectors.toSet());
    }

    private List<float[]> embedBatch(List<String> texts) {
        return embedEncodings(tokenizer.batchEncode(texts));
    }

    private List<float[]> embedEncodings(Encoding[] encodings) {
        int maxLength = java.util.Arrays.stream(encodings).mapToInt(encoding -> encoding.getIds().length).max().orElseThrow();
        long[] ids = new long[encodings.length * maxLength];
        long[] attentionMask = new long[encodings.length * maxLength];
        for (int index = 0; index < encodings.length; index++) {
            System.arraycopy(encodings[index].getIds(), 0, ids, index * maxLength, encodings[index].getIds().length);
            System.arraycopy(encodings[index].getAttentionMask(), 0, attentionMask, index * maxLength, encodings[index].getAttentionMask().length);
        }
        OnnxTensor tokenTypes = null;
        try (OnnxTensor inputIds = tensor(ids, encodings.length, maxLength); OnnxTensor attention = tensor(attentionMask, encodings.length, maxLength)) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("input_ids", inputIds);
            if (session.getInputNames().contains("attention_mask")) inputs.put("attention_mask", attention);
            if (session.getInputNames().contains("token_type_ids")) {
                tokenTypes = tensor(new long[ids.length], encodings.length, maxLength);
                inputs.put("token_type_ids", tokenTypes);
            }
            try (OrtSession.Result result = session.run(inputs)) {
                OnnxValue value = result.get(0);
                float[][][] embeddings = (float[][][]) value.getValue();
                return java.util.Arrays.stream(embeddings).map(embedding -> normalize(embedding[0])).toList();
            }
        } catch (OrtException exception) {
            throw new IllegalStateException("Не удалось вычислить embedding для чанка", exception);
        } finally {
            if (tokenTypes != null) tokenTypes.close();
        }
    }

    private OnnxTensor tensor(long[] values, int batchSize, int length) throws OrtException {
        return OnnxTensor.createTensor(OrtEnvironment.getEnvironment(), LongBuffer.wrap(values), new long[]{batchSize, length});
    }

    private static double cosine(float[] left, float[] right) {
        double result = 0;
        for (int index = 0; index < left.length; index++) result += left[index] * right[index];
        return result;
    }

    private static float[] normalize(float[] vector) {
        double length = 0;
        for (float value : vector) length += value * value;
        float[] normalized = new float[vector.length];
        for (int index = 0; index < vector.length; index++) normalized[index] = (float) (vector[index] / Math.sqrt(length));
        return normalized;
    }

    private static void requireModelFiles(Path modelDirectory) {
        if (modelDirectory.toString().isBlank() || !Files.isRegularFile(modelDirectory.resolve("model.onnx"))
                || !Files.isRegularFile(modelDirectory.resolve("tokenizer.json"))) {
            throw new IllegalStateException("Локальная embedding-модель не установлена: " + modelDirectory);
        }
    }

    @PreDestroy
    void close() throws OrtException {
        session.close();
    }

    private record ScoredChunk(int chunkNumber, double similarity) { }
    private record Window(int chunkNumber, Encoding encoding) { }
}
