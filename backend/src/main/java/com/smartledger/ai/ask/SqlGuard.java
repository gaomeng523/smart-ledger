package com.smartledger.ai.ask;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 只读 SQL 守卫：仅接受服务端编译器使用的单表查询子集。
 *
 * <p>固定 SELECT 与 FROM bill WHERE 的结构，用户和逻辑删除条件必须处于顶层。
 * 其余部分按词法白名单逐个校验，拒绝子查询、连接、注释、OR 和内部列。</p>
 */
public final class SqlGuard {

    /** 单次查询最大返回行数 */
    public static final int MAX_LIMIT = 200;
    /** 未写 LIMIT 时补的默认行数 */
    public static final int DEFAULT_LIMIT = 100;
    /** 服务端绑定的用户参数名 */
    public static final String OPENID_PARAM = "openid";

    private static final Pattern QUERY = Pattern.compile(
            "(?is)^SELECT\\s+(.+?)\\s+FROM\\s+bill\\s+WHERE\\s+openid\\s*=\\s*:openid"
                    + "(?:\\s+AND\\s+deleted\\s*=\\s*0)?(?=\\s|$)(.*)$");
    private static final Pattern LIMIT = Pattern.compile("(?i)\\s+LIMIT\\s+(\\d+)$");
    private static final Pattern TAIL = Pattern.compile("(?is)\\s+(AND|GROUP\\s+BY|ORDER\\s+BY)\\s+.+");
    private static final Pattern TOKEN = Pattern.compile(
            "\\s+|:[a-zA-Z][a-zA-Z0-9]*|[a-zA-Z_][a-zA-Z_0-9]*|[0-9]+|[(),=<>-]|' '|'%Y-%m'|'\\d{4}-\\d{2}-\\d{2}'");
    private static final Pattern PARAM = Pattern.compile(
            ":(billType|categories|channels|keyword|minAmount|maxAmount|start[01]|end[01]|children\\d+|parent\\d+)");
    private static final Set<String> WORDS = Set.of(
            "amount", "bill_type", "category_code", "pay_channel_code", "record_date",
            "sum", "count", "round", "avg", "max", "min", "coalesce", "abs", "date_format",
            "case", "when", "then", "else", "end", "as", "in", "not", "and",
            "income", "expense", "balance", "total", "cnt", "bill_count", "bucket",
            "first_total", "second_total", "difference",
            "first_count", "second_count", "count_difference", "order", "by", "group", "desc", "asc",
            "least", "greatest", "locate", "concat_ws");

    private SqlGuard() {
    }

    /**
     * 校验并归一化 SQL，缺少逻辑删除条件时在固定位置补全。
     *
     * @return 可直接交给参数化执行器执行的 SQL（已补 deleted 条件与 LIMIT）
     * @throws BizException 未通过校验时抛出 {@link ErrorCode#AI_SQL_REJECTED}
     */
    public static String normalize(String rawSql) {
        if (rawSql == null || rawSql.length() > 16384) {
            throw reject();
        }
        String sql = rawSql.trim();
        if (sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1).trim();
        }
        if (sql.contains(";")) {
            throw new BizException(ErrorCode.AI_SQL_REJECTED, "不允许多条语句");
        }
        if (sql.contains("--") || sql.contains("/*") || sql.contains("#")) {
            throw reject();
        }

        // 1. 隔离条件只允许出现在固定位置，其余位置均不得出现 openid 或 deleted
        Matcher query = QUERY.matcher(sql);
        if (!query.matches()) {
            throw reject();
        }
        String projection = query.group(1);
        checkTokens(projection.replaceAll("(?i)\\bCOUNT\\(\\*\\)", "COUNT(1)"), false);

        // 2. 仅允许结尾的单个整数 LIMIT，避免偏移量或额外子句绕过限制
        String tail = query.group(2);
        Matcher limit = LIMIT.matcher(tail);
        int rows = DEFAULT_LIMIT;
        if (limit.find()) {
            try {
                rows = Math.min(Integer.parseInt(limit.group(1)), MAX_LIMIT);
            } catch (NumberFormatException e) {
                throw reject();
            }
            tail = tail.substring(0, limit.start());
        }
        if (!tail.isEmpty() && !TAIL.matcher(tail).matches()) {
            throw reject();
        }
        checkTokens(tail, true);
        return "SELECT " + projection + " FROM bill WHERE openid = :openid AND deleted = 0"
                + tail + " LIMIT " + rows;
    }

    private static void checkTokens(String text, boolean filter) {
        Matcher matcher = TOKEN.matcher(text);
        int position = 0;
        int depth = 0;
        while (matcher.find()) {
            if (matcher.start() != position) {
                throw reject();
            }
            position = matcher.end();
            String token = matcher.group();
            char first = token.charAt(0);
            if (first == '(') {
                depth++;
            } else if (first == ')' && --depth < 0) {
                throw reject();
            } else if (first == ':' && !PARAM.matcher(token).matches()) {
                throw reject();
            } else if (Character.isLetter(first) || first == '_') {
                String word = token.toLowerCase(Locale.ROOT);
                if (!WORDS.contains(word) && !(filter && ("remark".equals(word) || "record_text".equals(word)))) {
                    throw reject();
                }
            }
        }
        if (position != text.length() || depth != 0) {
            throw reject();
        }
    }

    private static BizException reject() {
        return new BizException(ErrorCode.AI_SQL_REJECTED);
    }
}
