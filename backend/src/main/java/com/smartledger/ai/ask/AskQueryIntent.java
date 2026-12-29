package com.smartledger.ai.ask;

import java.math.BigDecimal;
import java.util.List;

/**
 * 模型仅描述查询口径，表名、列名、隔离条件与表达式均由服务端决定。
 */
public record AskQueryIntent(Mode mode, Metric metric, Integer billType, List<Range> ranges,
                             List<String> categoryCodes, Boolean exactCategory, Boolean excludeCategories,
                             List<String> payChannelCodes, String keyword, BigDecimal minAmount,
                             BigDecimal maxAmount, Boolean minExclusive, Boolean maxExclusive,
                             Dimension groupBy, Direction direction, Integer limit) {

    public enum Mode { AGGREGATE, GROUP, COMPARE, DETAIL }

    public enum Metric { SUM, COUNT, AVG, MAX, MIN, BALANCE, SUMMARY }

    public enum Dimension { MONTH, DAY, CATEGORY, PARENT_CATEGORY, CHANNEL }

    public enum Direction { ASC, DESC }

    /** 日期含首不含尾。 */
    public record Range(String start, String end) {
    }
}
