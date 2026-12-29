package com.smartledger.ai.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.client.ModelCallExecutor;
import com.smartledger.config.RagProperties;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 文本向量客户端（OpenAI 兼容协议 /embeddings）。
 *
 * <p>用于把「示例库」和「用户输入」映射到同一向量空间，做相似度召回。
 * 与对话模型解耦，换供应商只需改 base-url / embedding-model。</p>
 */
@Component
public class EmbeddingClient {

    /** 百炼单次最多 10 条文本 */
    private static final int BATCH_SIZE = 10;

    static final int MAX_DIMENSIONS = 4096;
    private final ModelCallExecutor calls;
    private final RestClient restClient;
    private final RagProperties properties;
    private final ObjectMapper objectMapper;

    public EmbeddingClient(RagProperties properties, ObjectMapper objectMapper, ModelCallExecutor calls) {
        this.calls = calls;
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.max(1, Math.min(1000, properties.getConnectTimeout())));
        factory.setReadTimeout(Math.max(1, Math.min(2000, properties.getReadTimeout())));
        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    /**
     * 批量向量化，返回顺序与入参一致。
     */
    public List<double[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return new ArrayList<>();
        }
        // 多个批次共用初始化预算，单条检索失败时及时让出主模型调用时间。
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(texts.size() == 1 ? 1500 : 3800);
        List<double[]> vectors = new ArrayList<>(texts.size());
        for (int from = 0; from < texts.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, texts.size());
            List<String> batch = texts.subList(from, to);
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            vectors.addAll(calls.execute(ModelCallExecutor.Platform.EMBEDDING, remaining, 0, () -> embedBatch(batch)));
        }
        return vectors;
    }

    private List<double[]> embedBatch(List<String> batch) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", properties.getEmbeddingModel());
        body.put("input", batch);
        body.put("encoding_format", "float");

        String responseJson = restClient.post()
                .uri("/embeddings")
                .header("Authorization", "Bearer " + properties.getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);

        if (!StringUtils.hasText(responseJson)) {
            throw new IllegalStateException("向量服务返回为空");
        }
        try {
            JsonNode root = objectMapper.readTree(responseJson);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.size() != batch.size()) {
                throw new IllegalStateException("向量服务返回条数不匹配: " + data.size());
            }
            // 按 index 还原顺序，避免服务端乱序
            double[][] ordered = new double[batch.size()][];
            for (JsonNode item : data) {
                int index = item.path("index").asInt(0);
                JsonNode embedding = item.path("embedding");
                if (!embedding.isArray() || embedding.isEmpty() || embedding.size() > MAX_DIMENSIONS) {
                    throw new IllegalStateException("向量维度异常");
                }
                double[] vector = new double[embedding.size()];
                for (int i = 0; i < vector.length; i++) {
                    if (!embedding.get(i).isNumber() || !Double.isFinite(embedding.get(i).asDouble())) {
                        throw new IllegalStateException("向量数值异常");
                    }
                    vector[i] = embedding.get(i).asDouble();
                }
                if (index >= 0 && index < ordered.length) {
                    ordered[index] = vector;
                }
            }
            List<double[]> result = new ArrayList<>(batch.size());
            for (double[] vector : ordered) {
                if (vector == null) {
                    throw new IllegalStateException("向量服务返回缺少向量");
                }
                result.add(vector);
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("向量化失败");
        }
    }
}
