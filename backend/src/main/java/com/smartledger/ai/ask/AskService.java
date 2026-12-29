package com.smartledger.ai.ask;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.client.DeepSeekClient;
import com.smartledger.ai.dto.DeepSeekResult;
import com.smartledger.ai.parse.UserRateLimiter;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.AskAnswerDTO;
import com.smartledger.service.AiParseLogService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * 智能账单问答：自然语言 → 结构化意图 → 服务端编译 SQL → 只读执行 → 中文回答。
 *
 * <p>两段式调用：第一段让模型产出查询意图（由 {@link AskSqlCompiler} 编译），
 * 第二段把结果集转成口语化回答；回答生成失败时用结果集模板兜底，保证接口可用。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AskService {

    private static final int INTENT_MAX_TOKENS = 512;

    private static final int ANSWER_MAX_TOKENS = 256;

    /** 喂给回答模型的明细行数上限，避免长结果把 Prompt 撑爆 */
    private static final int ANSWER_ROW_LIMIT = 10;

    private static final Set<String> PUBLIC_COLUMNS = Set.of(
            "record_date", "bill_type", "category_code", "pay_channel_code", "amount",
            "income", "expense", "balance", "bill_count", "total", "bucket", "first_total", "second_total", "difference",
            "first_count", "second_count", "count_difference");

    private final DeepSeekClient deepSeekClient;
    private final AskPromptBuilder askPromptBuilder;
    private final BillQueryExecutor billQueryExecutor;
    private final AskSqlCompiler compiler;
    private final AiParseLogService aiParseLogService;
    private final AiProperties aiProperties;
    private final ObjectMapper objectMapper;

    private final UserRateLimiter rateLimiter;

    /**
     * 面向接口的问答入口：带单用户限流。
     */
    public AskAnswerDTO ask(String openid, String question) {
        rateLimiter.check(UserRateLimiter.Scene.ASK, openid);
        return answer(openid, question);
    }

    /**
     * 不带限流的问答（供离线评测批量调用）。
     */
    public AskAnswerDTO answer(String openid, String question) {
        if (!aiProperties.isEnabled()) {
            throw new BizException(ErrorCode.AI_PARSE_FAILED, "智能问答暂未开启");
        }
        long start = System.nanoTime();
        try {
            // 1. 模型只能选择查询口径，不能提供 SQL 或用户身份
            DeepSeekResult plan = deepSeekClient.chatContent(
                    askPromptBuilder.buildIntentPrompt(), question, INTENT_MAX_TOKENS);
            AskSqlCompiler.Query query = compiler.compile(plan.getContent());

            // 2. 接口与回答模型共用过滤后的数据，避免内部字段进入任一出口
            List<Map<String, Object>> rows = publicRows(billQueryExecutor.execute(openid, query));
            // 3. 查询结果优先，整次问答留出约两秒给网关及小程序传输。
            long remaining = 13000 - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            String answer = remaining < 200 ? fallbackAnswer(rows) : buildAnswer(question, rows, remaining);
            long cost = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            aiParseLogService.record(openid, "[问答]" + question, plan.getContent(),
                    aiProperties.getModel(), true, null, null, cost,
                    plan.getPromptTokens(), plan.getCompletionTokens());

            AskAnswerDTO dto = new AskAnswerDTO();
            dto.setAnswer(answer);
            dto.setSql(query.sql());
            dto.setRows(rows);
            dto.setLatencyMs(cost);
            return dto;
        } catch (BizException e) {
            aiParseLogService.record(openid, "[问答]" + question, null,
                    aiProperties.getModel(), false, String.valueOf(e.getCode()), e.getMessage(),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start), null, null);
            throw e;
        }
    }

    private List<Map<String, Object>> publicRows(List<Map<String, Object>> results) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> result : results) {
            Map<String, Object> row = new LinkedHashMap<>();
            result.forEach((key, value) -> {
                if (PUBLIC_COLUMNS.contains(key.toLowerCase(Locale.ROOT))) {
                    row.put(key, value);
                }
            });
            rows.add(row);
        }
        return rows;
    }

    private String buildAnswer(String question, List<Map<String, Object>> rows, long remainingMs) {
        String rowsJson = serializeRows(rows);
        try {
            DeepSeekResult result = deepSeekClient.polish(
                    askPromptBuilder.buildAnswerPrompt(rowsJson), question, ANSWER_MAX_TOKENS, remainingMs);
            JsonNode node = objectMapper.readTree(result.getContent());
            String answer = node.path("answer").asText("");
            if (!answer.isBlank()) {
                return answer.trim();
            }
        } catch (Exception e) {
            log.warn("platform=DEEPSEEK type={}", e.getClass().getSimpleName());
        }
        return fallbackAnswer(rows);
    }

    private String serializeRows(List<Map<String, Object>> rows) {
        List<Map<String, Object>> limited = rows.size() <= ANSWER_ROW_LIMIT
                ? rows
                : rows.subList(0, ANSWER_ROW_LIMIT);
        try {
            return objectMapper.writeValueAsString(limited);
        } catch (Exception e) {
            return "[]";
        }
    }

    /**
     * 回答模型不可用时的兜底：直接用结果集拼一句中文，保证用户始终能看到数字。
     */
    private String fallbackAnswer(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) {
            return "没有查到符合条件的账单记录。";
        }
        Map<String, Object> row = rows.get(0);
        List<String> parts = new ArrayList<>();
        row.forEach((column, value) -> parts.add(column + " " + formatCell(column, value)));
        return "查询结果：" + String.join("，", parts) + "。";
    }

    private String formatCell(String column, Object value) {
        if (value == null) {
            return "-";
        }
        if (value instanceof BigDecimal decimal) {
            return stripZeros(decimal) + unitOf(column);
        }
        if (value instanceof Number number) {
            return number + unitOf(column);
        }
        return value.toString();
    }

    private String stripZeros(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 2 ? stripped.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                : stripped.toPlainString();
    }

    private String unitOf(String column) {
        return switch (column.toLowerCase(Locale.ROOT)) {
            case "bill_count", "first_count", "second_count", "count_difference" -> " 笔";
            case "bucket", "bill_type", "record_date", "category_code", "pay_channel_code" -> "";
            default -> " 元";
        };
    }
}
