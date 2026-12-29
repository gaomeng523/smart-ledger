package com.smartledger.ai.ask;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.ask.AskQueryIntent.Dimension;
import com.smartledger.ai.ask.AskQueryIntent.Metric;
import com.smartledger.ai.ask.AskQueryIntent.Mode;
import com.smartledger.ai.ask.AskQueryIntent.Range;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.service.DictService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 账单问答 SQL 编译器。仅拼接固定模板、枚举及受限整数，所有筛选值均通过命名参数绑定。
 */
@Component
@RequiredArgsConstructor
public class AskSqlCompiler {

    private final ObjectMapper objectMapper;
    private final DictService dictService;

    public record Query(String sql, Map<String, Object> params) {
    }

    public Query compile(String content) {
        // 1. 严格解析独立 JSON 对象，拒绝未知字段、重复键、数字枚举和尾随内容
        require(content != null && content.length() <= 8192);
        AskQueryIntent intent;
        try {
            intent = objectMapper.readerFor(AskQueryIntent.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readValue(content);
        } catch (JsonProcessingException e) {
            throw new BizException(ErrorCode.AI_SQL_REJECTED);
        }
        require(intent != null && intent.mode() != null);
        require((intent.mode() == Mode.GROUP) == (intent.groupBy() != null));
        List<Range> ranges = intent.ranges() == null ? List.of() : intent.ranges();
        require(intent.mode() == Mode.COMPARE ? ranges.size() == 2 : ranges.size() <= 1);
        Metric metric = intent.metric() == null ? Metric.SUM : intent.metric();
        require(metric != Metric.SUMMARY || intent.mode() == Mode.AGGREGATE);
        require((metric != Metric.BALANCE && metric != Metric.SUMMARY) || intent.billType() == null);

        // 2. 校验筛选值，用户身份只在执行器中绑定
        Map<String, Object> params = new HashMap<>();
        List<String> filters = filters(intent, params);
        for (int i = 0; i < ranges.size(); i++) {
            Range range = ranges.get(i);
            require(range != null && range.start() != null && range.end() != null);
            try {
                LocalDate start = LocalDate.parse(range.start());
                LocalDate end = LocalDate.parse(range.end());
                require(start.isBefore(end) && start.getYear() >= 1000 && end.getYear() <= 9999);
                params.put("start" + i, start);
                params.put("end" + i, end);
            } catch (DateTimeParseException e) {
                throw new BizException(ErrorCode.AI_SQL_REJECTED);
            }
        }
        if (ranges.size() == 1) {
            filters.add(period(0));
        } else if (ranges.size() == 2) {
            filters.add("record_date >= LEAST(:start0, :start1) AND record_date < GREATEST(:end0, :end1)");
        }

        // 3. 选择固定投影、分组与排序，隔离条件不接受模型输入
        String direction = intent.direction() == AskQueryIntent.Direction.ASC ? " ASC" : " DESC";
        String projection;
        String tail = "";
        switch (intent.mode()) {
            case DETAIL -> {
                projection = "record_date, bill_type, category_code, pay_channel_code, amount";
                tail = " ORDER BY amount" + direction + ", record_date DESC";
            }
            case GROUP -> {
                String alias = metric == Metric.COUNT ? "bill_count" : "total";
                projection = dimension(intent.groupBy(), params) + " AS bucket, " + aggregate(metric, null) + " AS " + alias;
                tail = " GROUP BY bucket ORDER BY " + alias + direction + ", bucket ASC";
            }
            case COMPARE -> {
                String first = aggregate(metric, period(0));
                String second = aggregate(metric, period(1));
                String firstAlias = metric == Metric.COUNT ? " AS first_count, " : " AS first_total, ";
                String secondAlias = metric == Metric.COUNT ? " AS second_count, " : " AS second_total, ";
                String differenceAlias = metric == Metric.COUNT ? " AS count_difference" : " AS difference";
                projection = first + firstAlias + second + secondAlias + "ABS(" + first + " - " + second + ")" + differenceAlias;
            }
            case AGGREGATE -> projection = metric == Metric.SUMMARY
                    ? "COALESCE(SUM(CASE WHEN bill_type = 1 THEN amount ELSE 0 END), 0) AS income, "
                    + "COALESCE(SUM(CASE WHEN bill_type = 0 THEN amount ELSE 0 END), 0) AS expense, "
                    + aggregate(Metric.BALANCE, null) + " AS balance, COUNT(*) AS bill_count"
                    : aggregate(metric, null) + (metric == Metric.COUNT ? " AS bill_count" : " AS total");
            default -> throw new BizException(ErrorCode.AI_SQL_REJECTED);
        }
        int limit = intent.limit() == null ? SqlGuard.DEFAULT_LIMIT : intent.limit();
        require(limit > 0);
        String sql = "SELECT " + projection + " FROM bill WHERE openid = :openid AND deleted = 0"
                + (filters.isEmpty() ? "" : " AND (" + String.join(" AND ", filters) + ")")
                + tail + " LIMIT " + Math.min(limit, SqlGuard.MAX_LIMIT);
        return new Query(SqlGuard.normalize(sql), Map.copyOf(params));
    }

    private List<String> filters(AskQueryIntent intent, Map<String, Object> params) {
        List<String> filters = new ArrayList<>();
        if (intent.billType() != null) {
            require(intent.billType() == 0 || intent.billType() == 1);
            filters.add("bill_type = :billType");
            params.put("billType", intent.billType());
        }
        if (intent.categoryCodes() != null && !intent.categoryCodes().isEmpty()) {
            List<DictItemDTO> categories = dictService.listCategories();
            Set<String> codes = checkedCodes(intent.categoryCodes(), categories);
            if (!Boolean.TRUE.equals(intent.exactCategory())) {
                for (DictItemDTO item : categories) {
                    if (item.getParentCode() != null && intent.categoryCodes().contains(item.getParentCode())) {
                        codes.add(item.getCode());
                    }
                }
            }
            filters.add(Boolean.TRUE.equals(intent.excludeCategories())
                    ? "category_code NOT IN (:categories)" : "category_code IN (:categories)");
            params.put("categories", List.copyOf(codes));
        }
        if (intent.payChannelCodes() != null && !intent.payChannelCodes().isEmpty()) {
            filters.add("pay_channel_code IN (:channels)");
            params.put("channels", checkedCodes(intent.payChannelCodes(), dictService.listChannels()));
        }
        if (intent.keyword() != null && !intent.keyword().isBlank()) {
            require(intent.keyword().length() <= 100);
            filters.add("LOCATE(:keyword, CONCAT_WS(' ', remark, record_text)) > 0");
            params.put("keyword", intent.keyword().trim());
        }
        BigDecimal min = intent.minAmount();
        BigDecimal max = intent.maxAmount();
        boolean minExclusive = Boolean.TRUE.equals(intent.minExclusive());
        boolean maxExclusive = Boolean.TRUE.equals(intent.maxExclusive());
        require(!minExclusive || min != null);
        require(!maxExclusive || max != null);
        if (min != null && max != null) {
            int order = min.compareTo(max);
            require(order < 0 || (order == 0 && !minExclusive && !maxExclusive));
        }
        if (min != null) {
            requireAmount(min);
            filters.add(minExclusive ? "amount > :minAmount" : "amount >= :minAmount");
            params.put("minAmount", min);
        }
        if (max != null) {
            requireAmount(max);
            filters.add(maxExclusive ? "amount < :maxAmount" : "amount <= :maxAmount");
            params.put("maxAmount", max);
        }
        return filters;
    }

    private void requireAmount(BigDecimal amount) {
        require(amount.signum() >= 0 && amount.scale() >= -8 && amount.scale() <= 2
                && amount.compareTo(new BigDecimal("99999999.99")) <= 0);
    }

    private Set<String> checkedCodes(List<String> codes, List<DictItemDTO> dict) {
        require(codes.size() <= 100);
        Set<String> allowed = dict.stream().map(DictItemDTO::getCode).collect(Collectors.toSet());
        require(codes.stream().allMatch(code -> code != null && allowed.contains(code)));
        return new LinkedHashSet<>(codes);
    }

    private String period(int index) {
        return "record_date >= :start" + index + " AND record_date < :end" + index;
    }

    private String aggregate(Metric metric, String period) {
        String value = metric == Metric.BALANCE ? "CASE WHEN bill_type = 1 THEN amount ELSE -amount END" : "amount";
        if (period != null) {
            value = "CASE WHEN " + period + " THEN " + value + " END";
        }
        return switch (metric) {
            case COUNT -> period == null ? "COUNT(*)" : "COALESCE(SUM(CASE WHEN " + period + " THEN 1 ELSE 0 END), 0)";
            case AVG -> "COALESCE(ROUND(AVG(" + value + "), 2), 0)";
            case MAX, MIN, SUM -> "COALESCE(" + metric.name() + "(" + value + "), 0)";
            case BALANCE -> "COALESCE(SUM(" + value + "), 0)";
            default -> throw new BizException(ErrorCode.AI_SQL_REJECTED);
        };
    }

    private String dimension(Dimension dimension, Map<String, Object> params) {
        return switch (dimension) {
            case DAY -> "record_date";
            case MONTH -> "DATE_FORMAT(record_date, '%Y-%m')";
            case CATEGORY -> "category_code";
            case CHANNEL -> "pay_channel_code";
            case PARENT_CATEGORY -> parentCategory(params);
        };
    }

    /** 一级分类汇总按真实字典映射，不能按编码前缀猜测。 */
    private String parentCategory(Map<String, Object> params) {
        Map<String, List<String>> children = dictService.listCategories().stream()
                .filter(item -> item.getParentCode() != null && !item.getParentCode().isBlank())
                .collect(Collectors.groupingBy(DictItemDTO::getParentCode,
                        Collectors.mapping(DictItemDTO::getCode, Collectors.toList())));
        if (children.isEmpty()) {
            return "category_code";
        }
        StringBuilder sql = new StringBuilder("CASE");
        int i = 0;
        for (var entry : children.entrySet()) {
            sql.append(" WHEN category_code IN (:children").append(i).append(") THEN :parent").append(i);
            params.put("children" + i, entry.getValue());
            params.put("parent" + i, entry.getKey());
            i++;
        }
        return sql.append(" ELSE category_code END").toString();
    }

    private void require(boolean valid) {
        if (!valid) {
            throw new BizException(ErrorCode.AI_SQL_REJECTED);
        }
    }
}
