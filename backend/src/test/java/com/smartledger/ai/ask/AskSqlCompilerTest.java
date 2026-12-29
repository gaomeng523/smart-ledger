package com.smartledger.ai.ask;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.service.DictService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AskSqlCompilerTest {

    private final DictService dict = mock(DictService.class);
    private final AskSqlCompiler compiler = new AskSqlCompiler(new ObjectMapper(), dict);

    @Test
    void bindsValuesAndExpandsCategoriesByParent() {
        categories();
        when(dict.listChannels()).thenReturn(List.of(item("WECHAT", null)));
        AskSqlCompiler.Query query = compiler.compile("""
                {"mode":"AGGREGATE","billType":0,"categoryCodes":["MEDICAL"],"excludeCategories":true,
                 "payChannelCodes":["WECHAT"],"minAmount":1,"maxAmount":200,"keyword":"abc'%_",
                 "ranges":[{"start":"2026-01-01","end":"2026-02-01"}]}
                """);
        assertThat(query.sql()).contains("WHERE openid = :openid AND deleted = 0 AND (",
                "NOT IN (:categories)", "IN (:channels)", ":keyword", ":start0", ":end0", ":minAmount", ":maxAmount")
                .doesNotContain("abc", "MEDICAL", "WECHAT");
        assertThat(query.params()).containsEntry("categories", List.of("MEDICAL", "MED_CLINIC"))
                .containsEntry("keyword", "abc'%_").doesNotContainKey("openid");
        assertThat(compiler.compile("""
                {"mode":"AGGREGATE","categoryCodes":["MEDICAL"],"exactCategory":true}
                """).params()).containsEntry("categories", List.of("MEDICAL"));
    }

    @Test
    void preservesThresholdsAndDistinguishesStrictFromInclusiveComparisons() {
        var lower = compiler.compile("""
                {"mode":"AGGREGATE","metric":"COUNT","minAmount":120,"minExclusive":true,"maxAmount":200}
                """);
        assertThat(lower.sql()).contains("amount > :minAmount", "amount <= :maxAmount");
        assertThat(lower.params()).containsEntry("minAmount", new BigDecimal("120"));
        var upper = compiler.compile("""
                {"mode":"AGGREGATE","minAmount":30,"maxAmount":120,"maxExclusive":true}
                """);
        assertThat(upper.sql()).contains("amount >= :minAmount", "amount < :maxAmount");
        assertThat(compiler.compile("""
                {"mode":"AGGREGATE","minAmount":120,"maxAmount":120}
                """).sql()).contains("amount >= :minAmount", "amount <= :maxAmount");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"minExclusive\":true", "\"maxExclusive\":true",
            "\"minAmount\":120,\"maxAmount\":120,\"minExclusive\":true",
            "\"minAmount\":120,\"maxAmount\":120,\"maxExclusive\":true"})
    void rejectsMissingOrConflictingThresholds(String filter) {
        assertThrows(BizException.class, () -> compiler.compile("{\"mode\":\"AGGREGATE\"," + filter + "}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"MONTH", "DAY", "CATEGORY", "CHANNEL", "PARENT_CATEGORY"})
    void ranksByApprovedDimension(String group) {
        categories();
        var query = compiler.compile("""
                {"mode":"GROUP","groupBy":"%s","metric":"COUNT","limit":5,"direction":"ASC"}
                """.formatted(group));
        assertThat(query.sql()).contains("COUNT(*)", "GROUP BY bucket ORDER BY bill_count ASC").endsWith("LIMIT 5");
        assertThat(SqlGuard.normalize(query.sql())).isEqualTo(query.sql());
        if ("PARENT_CATEGORY".equals(group)) {
            assertThat(query.params()).containsEntry("parent0", "MEDICAL")
                    .containsEntry("children0", List.of("MED_CLINIC"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"BALANCE", "SUM", "COUNT", "AVG", "MAX", "MIN"})
    void comparesTwoPeriodsWithAbsoluteDifference(String metric) {
        var query = compiler.compile("""
                {"mode":"COMPARE","metric":"%s","ranges":[{"start":"2026-02-01","end":"2026-03-01"},
                {"start":"2026-01-01","end":"2026-02-01"}]}
                """.formatted(metric));
        String unit = "COUNT".equals(metric) ? "count" : "total";
        assertThat(query.sql()).contains("first_" + unit, "second_" + unit, "ABS(", "difference", ":start0", ":end1");
        assertThat(SqlGuard.normalize(query.sql())).isEqualTo(query.sql());
    }

    @Test
    void supportsSummaryAndMostExpensiveDetail() {
        assertThat(compiler.compile("""
                {"mode":"AGGREGATE","metric":"SUMMARY"}
                """).sql()).contains("income", "expense", "balance", "bill_count");
        assertThat(compiler.compile("""
                {"mode":"DETAIL","billType":0,"limit":1}
                """).sql()).contains("record_date", "ORDER BY amount DESC").endsWith("LIMIT 1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT amount FROM bill", "{\"mode\":\"DETAIL\",\"sql\":\"SELECT 1\"}",
            "{\"mode\":\"DETAIL\",\"openid\":\"other\"}", "{\"mode\":\"DETAIL\",\"limit\":-1}",
            "{\"mode\":\"GROUP\",\"groupBy\":\"openid\"}", "{\"mode\":\"COMPARE\"}",
            "{\"mode\":\"DETAIL\",\"direction\":\"DESC;\"}", "{\"mode\":\"DETAIL\",\"billType\":2}",
            "{\"mode\":\"DETAIL\",\"mode\":\"AGGREGATE\"}", "{\"mode\":\"AGGREGATE\"} {}"})
    void rejectsUntrustedStructure(String content) {
        assertThat(assertThrows(BizException.class, () -> compiler.compile(content)).getCode()).isEqualTo(1008);
    }

    @Test
    void executorBindsSessionOwnerLastAndKeepsKeywordOutOfSql() throws Exception {
        // 使用模拟 JDBC 连接验证 Spring 命名参数展开和真实绑定顺序
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(mock(ResultSet.class));
        var compiled = compiler.compile("""
                {"mode":"DETAIL","keyword":"test'keyword"}
                """);
        var query = new AskSqlCompiler.Query(compiled.sql(), Map.of("openid", "other", "keyword", "test'keyword"));
        new BillQueryExecutor(source).execute("owner", query);

        verify(connection).prepareStatement(compiled.sql().replace(":openid", "?").replace(":keyword", "?"));
        verify(statement).setString(1, "owner");
        verify(statement).setString(2, "test'keyword");
    }

    @Test
    void executorRechecksBoundaryBeforeJdbc() {
        DataSource source = mock(DataSource.class);
        BillQueryExecutor executor = new BillQueryExecutor(source);
        var invalid = new AskSqlCompiler.Query("SELECT amount FROM bill WHERE openid = :openid OR amount > 0", Map.of());
        assertThat(assertThrows(BizException.class, () -> executor.execute("owner", invalid)).getCode()).isEqualTo(1008);
        verifyNoInteractions(source);
    }

    private void categories() {
        when(dict.listCategories()).thenReturn(List.of(item("MEDICAL", null), item("MED_CLINIC", "MEDICAL")));
    }

    private DictItemDTO item(String code, String parent) {
        return new DictItemDTO(code, code, 0, 1, parent, parent == null ? 1 : 2, null);
    }
}
