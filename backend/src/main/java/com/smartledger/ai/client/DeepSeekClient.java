package com.smartledger.ai.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.dto.AiRawResponse;
import com.smartledger.ai.dto.DeepSeekResult;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.AiProperties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DeepSeek Chat Completions 客户端：封装 HTTP 调用、超时、重试与异常转换。
 */
@Component
public class DeepSeekClient {

    /** 解析结果通常不到 150 token；留足余量避免 JSON 被截断 */
    private static final int MAX_TOKENS = 1024;

    private final RestClient restClient;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;
    private final ModelCallExecutor calls;

    public DeepSeekClient(@Qualifier("aiRestClient") RestClient restClient,
                          AiProperties aiProperties,
                          ObjectMapper objectMapper, ModelCallExecutor calls) {
        this.restClient = restClient;
        this.aiProperties = aiProperties;
        this.objectMapper = objectMapper;
        this.calls = calls;
    }

    /**
     * 调用模型并解析为记账解析结构（{@link AiRawResponse}）。
     */
    public DeepSeekResult chat(String systemPrompt, String userText) {
        return calls.execute(ModelCallExecutor.Platform.DEEPSEEK, 8000, aiProperties.getMaxRetries(), () -> {
            DeepSeekResult result = request(systemPrompt, userText, MAX_TOKENS);
            try {
                result.setRaw(objectMapper.readValue(result.getContent(), AiRawResponse.class));
                return result;
            } catch (Exception e) {
                throw new BizException(ErrorCode.AI_OUTPUT_INVALID, "AI 输出格式非法");
            }
        });
    }

    /** 通用对话，供问答意图、月报和洞察使用。 */
    public DeepSeekResult chatContent(String systemPrompt, String userText, int maxTokens) {
        return calls.execute(ModelCallExecutor.Platform.DEEPSEEK, 8000, aiProperties.getMaxRetries(),
                () -> request(systemPrompt, userText, maxTokens));
    }

    /** 二轮润色不重试，剩余预算不足时由调用方直接使用模板。 */
    public DeepSeekResult polish(String systemPrompt, String userText, int maxTokens, long remainingMs) {
        return calls.execute(ModelCallExecutor.Platform.DEEPSEEK, Math.min(1500, remainingMs), 0,
                () -> request(systemPrompt, userText, maxTokens));
    }

    private DeepSeekResult request(String systemPrompt, String userText, int maxTokens) {
        if (!StringUtils.hasText(aiProperties.getApiKey())) {
            throw new BizException(ErrorCode.AI_PARSE_FAILED, "智能服务暂未配置");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", aiProperties.getModel());
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userText)
        ));
        body.put("response_format", Map.of("type", "json_object"));
        body.put("temperature", aiProperties.getTemperature());
        body.put("max_tokens", maxTokens);
        body.put("stream", false);

        String response = restClient.post()
                .uri("/chat/completions")
                .header("Authorization", "Bearer " + aiProperties.getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        return parseResponse(response);
    }

    private DeepSeekResult parseResponse(String responseJson) {
        if (!StringUtils.hasText(responseJson)) {
            throw new BizException(ErrorCode.AI_PARSE_FAILED, "AI 返回为空");
        }
        try {
            JsonNode root = objectMapper.readTree(responseJson);
            if (root.hasNonNull("error")) {
                throw new BizException(ErrorCode.AI_PARSE_FAILED,
                        "AI 服务暂时不可用");
            }
            JsonNode contentNode = root.path("choices").path(0).path("message").path("content");
            if (contentNode.isMissingNode() || contentNode.isNull()) {
                throw new BizException(ErrorCode.AI_PARSE_FAILED, "AI 返回缺少 content 字段");
            }
            String content = contentNode.asText();

            DeepSeekResult result = new DeepSeekResult();
            result.setContent(content);
            JsonNode usage = root.path("usage");
            if (!usage.isMissingNode()) {
                result.setPromptTokens(usage.path("prompt_tokens").asInt(0));
                result.setCompletionTokens(usage.path("completion_tokens").asInt(0));
            }
            return result;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.AI_PARSE_FAILED, "AI 响应解析失败");
        }
    }
}
