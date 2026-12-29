package com.smartledger.ai.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smartledger.config.RagProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * 示例检索服务：把用户输入向量化，从示例库召回语义最接近的历史记账，
 * 供 Prompt 作为 few-shot 参考。首次调用时懒加载并缓存向量，失败即降级为空结果。
 */
@Slf4j
@Service
public class RagService {

    private final RagProperties properties;
    private final EmbeddingClient embeddingClient;
    private final ObjectMapper objectMapper;

    static final int MAX_EXAMPLES = 500;
    private static final long COOLDOWN_MS = 45000;
    private final Clock clock;
    private final AtomicBoolean loading = new AtomicBoolean();
    private volatile long retryAt;
    private volatile Snapshot snapshot;

    private record Snapshot(List<RagExample> examples, List<double[]> vectors) {
    }

    /** 查询向量缓存：同一句话短时间内重复解析不重复计费 */
    private final Cache<String, double[]> queryCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(10))
            .maximumSize(500)
            .build();

    public RagService(RagProperties properties, EmbeddingClient embeddingClient, ObjectMapper objectMapper, Clock clock) {
        this.clock = clock;
        this.properties = properties;
        this.embeddingClient = embeddingClient;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return properties.isEnabled() && StringUtils.hasText(properties.getApiKey());
    }

    /**
     * 召回与输入最相似的 Top-K 示例；未开启、初始化失败或无命中时返回空列表。
     */
    public List<RagExample> retrieve(String query) {
        if (!isEnabled() || !StringUtils.hasText(query)) {
            return new ArrayList<>();
        }
        ensureReady();
        Snapshot current = snapshot;
        if (current == null) {
            return new ArrayList<>();
        }

        double[] queryVector;
        try {
            queryVector = queryCache.get(query, this::embedOne);
            if (queryVector.length != current.vectors().get(0).length) {
                queryCache.invalidate(query);
                return List.of();
            }
        } catch (Exception e) {
            log.warn("platform=EMBEDDING type={}", e.getClass().getSimpleName());
            return new ArrayList<>();
        }

        List<RagExample> examples = current.examples();
        List<Scored> scored = new ArrayList<>(examples.size());
        for (int i = 0; i < examples.size(); i++) {
            scored.add(new Scored(examples.get(i), cosine(queryVector, current.vectors().get(i))));
        }
        return scored.stream()
                .filter(item -> item.score >= properties.getMinScore())
                .sorted(Comparator.comparingDouble((Scored item) -> item.score).reversed())
                .limit(Math.max(1, properties.getTopK()))
                .map(item -> item.example)
                .collect(Collectors.toList());
    }

    /** 示例库规模，供日志与评测使用 */
    public int size() {
        return snapshot == null ? 0 : snapshot.examples().size();
    }

    private double[] embedOne(String text) {
        return copyVector(embeddingClient.embed(List.of(text)).get(0));
    }

    private double[] copyVector(double[] vector) {
        if (vector == null || vector.length == 0 || vector.length > EmbeddingClient.MAX_DIMENSIONS) {
            throw new IllegalStateException("向量维度异常");
        }
        return vector.clone();
    }

    private void ensureReady() {
        // 1. 只允许一个请求初始化，其余请求直接降级，避免排队等待。
        if (snapshot != null || clock.millis() < retryAt || !loading.compareAndSet(false, true)) {
            return;
        }
        try {
            if (snapshot != null || clock.millis() < retryAt) {
                return;
            }
            List<RagExample> examples = loadExamples();
            if (examples.isEmpty()) {
                throw new IllegalStateException("示例库为空");
            }
            List<double[]> vectors = embeddingClient.embed(examples.stream().map(RagExample::getText).toList());
            if (vectors.size() != examples.size()) {
                throw new IllegalStateException("示例与向量数量不匹配");
            }
            // 2. 校验并复制完整向量后再发布，失败时不暴露半成品。
            List<double[]> copies = vectors.stream().map(this::copyVector).toList();
            if (copies.stream().anyMatch(v -> v.length != copies.get(0).length)) {
                throw new IllegalStateException("向量维度不一致");
            }
            snapshot = new Snapshot(List.copyOf(examples), copies);
        } catch (Exception e) {
            retryAt = clock.millis() + COOLDOWN_MS;
            log.warn("platform=EMBEDDING type={}", e.getClass().getSimpleName());
        } finally {
            loading.set(false);
        }
    }

    private List<RagExample> loadExamples() throws Exception {
        List<RagExample> examples = new ArrayList<>();
        var resource = properties.getBankPath() != null && properties.getBankPath().startsWith("classpath:")
                ? new ClassPathResource(properties.getBankPath().substring("classpath:".length()))
                : new FileSystemResource(properties.getBankPath());

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (examples.size() < MAX_EXAMPLES && (line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                JsonNode node = objectMapper.readTree(trimmed);
                String text = node.path("text").asText("");
                String categoryCode = node.path("categoryCode").asText("");
                if (!StringUtils.hasText(text) || !StringUtils.hasText(categoryCode)) {
                    continue;
                }
                examples.add(new RagExample(
                        text,
                        new BigDecimal(node.path("amount").asText("0")),
                        categoryCode,
                        node.path("billType").asInt(0)));
            }
        }
        return examples;
    }

    private double cosine(double[] a, double[] b) {
        if (a == null || b == null || a.length != b.length) {
            return 0;
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    private static class Scored {
        private final RagExample example;
        private final double score;

        private Scored(RagExample example, double score) {
            this.example = example;
            this.score = score;
        }
    }
}
