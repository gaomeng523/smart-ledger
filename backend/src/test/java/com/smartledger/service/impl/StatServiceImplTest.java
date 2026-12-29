package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.smartledger.common.util.DateUtils;
import com.smartledger.dto.request.BillListQuery;
import com.smartledger.dto.response.StatCategoryDTO;
import com.smartledger.dto.response.StatMonthDTO;
import com.smartledger.dto.response.StatTrendDTO;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.DictService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.when;

/**
 * 统计口径单测：月度结余、无数据补零、环比基数缺失时不得除零。
 */
@ExtendWith(MockitoExtension.class)
class StatServiceImplTest {

    @Mock
    private BillMapper billMapper;

    @Mock
    private DictService dictService;

    private StatServiceImpl statService;

    @BeforeEach
    void setUp() {
        statService = new StatServiceImpl(billMapper, dictService);
    }

    @Test
    @DisplayName("月度统计：结余 = 收入 - 支出")
    void shouldCalculateBalance() {
        when(billMapper.selectMonthStat("u1", LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1)))
                .thenReturn(Map.of(
                        "income", new BigDecimal("1000.00"),
                        "expense", new BigDecimal("400.00"),
                        "billCount", 3L));

        StatMonthDTO dto = statService.month("u1", "2026-11");

        assertThat(dto.getMonth()).isEqualTo("2026-11");
        assertThat(dto.getIncome()).isEqualByComparingTo("1000.00");
        assertThat(dto.getExpense()).isEqualByComparingTo("400.00");
        assertThat(dto.getBalance()).isEqualByComparingTo("600.00");
        assertThat(dto.getBillCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("当月无账单时补零，不抛异常")
    void shouldReturnZerosWhenNoBills() {
        when(billMapper.selectMonthStat(anyString(), any(), any())).thenReturn(null);

        StatMonthDTO dto = statService.month("u1", null);

        assertThat(dto.getExpense()).isEqualByComparingTo("0");
        assertThat(dto.getIncome()).isEqualByComparingTo("0");
        assertThat(dto.getBalance()).isEqualByComparingTo("0");
        assertThat(dto.getBillCount()).isZero();
    }

    @Test
    @DisplayName("子分类归并后反超原第一名，下钻时同额按编码升序")
    void ranksAfterGroupingAndDrilling() {
        when(dictService.categoryParentMap()).thenReturn(Map.of("B", "FOOD", "A", "FOOD"));
        when(billMapper.selectCategoryStat("u1", 0, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 12, 1)))
                .thenReturn(List.of(Map.of("categoryCode", "BUS", "amount", 90),
                        Map.of("categoryCode", "B", "amount", 50),
                        Map.of("categoryCode", "A", "amount", 50),
                        Map.of("categoryCode", "FOOD", "amount", 10)));

        var all = statService.category("u1", "2026-11", 0, null);
        assertThat(all.getItems()).extracting(StatCategoryDTO.Item::getCategoryCode)
                .containsExactly("FOOD", "BUS");
        assertThat(all.getItems().get(0).getAmount()).isEqualByComparingTo("110");
        var detail = statService.category("u1", "2026-11", 0, "FOOD");
        assertThat(detail.getItems()).extracting(StatCategoryDTO.Item::getCategoryCode)
                .containsExactly("A", "B", "FOOD");
    }

    @Test
    @DisplayName("按日汇总超过 500 笔账单，月总额保留分和全部笔数")
    void dailyAggregatesAllDays() {
        BillListQuery query = new BillListQuery();
        query.setMonth("2026-11");
        when(billMapper.selectDailyStat(any())).thenReturn(List.of(
                Map.of("billDate", LocalDate.of(2026, 11, 1), "expense", "500.11",
                        "income", 10, "expenseCount", 500, "billCount", 501),
                Map.of("billDate", "2026-11-30", "expense", "0.12",
                        "income", 20, "expenseCount", 1, "billCount", 2)));

        var stat = statService.daily("u1", query);
        assertThat(stat.getMonth()).isEqualTo("2026-11");
        assertThat(stat.getDays()).hasSize(2);
        assertThat(stat.getDays().get(0).getDate()).isEqualTo("2026-11-01");
        assertThat(stat.getDays().get(0).getBillCount()).isEqualTo(501);
        assertThat(stat.getBillCount()).isEqualTo(503);
        assertThat(stat.getExpenseCount()).isEqualTo(501);
        assertThat(stat.getExpense()).isEqualByComparingTo("500.23");
        assertThat(stat.getIncome()).isEqualByComparingTo("30");
        assertThat(stat.getBalance()).isEqualByComparingTo("-470.23");
    }

    @Test
    @DisplayName("离线生成日统计 SQL，限定用户、逻辑删除、月份和筛选条件，空结果返回零")
    void dailySqlKeepsScopeAndFiltersWithoutPagination() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.addMapper(BillMapper.class);
        doCallRealMethod().when(billMapper).selectDailyStat(any());
        when(billMapper.selectMaps(any())).thenAnswer(call -> {
            QueryWrapper<?> wrapper = call.getArgument(0);
            String sql = config.getMappedStatement(BillMapper.class.getName() + ".selectMaps")
                    .getBoundSql(Map.of("ew", wrapper)).getSql().replaceAll("\\s+", " ");
            assertThat(sql).contains("deleted=0", "openid = ?", "record_date >= ?", "record_date < ?",
                    "record_date <= ?", "bill_type = ?", "category_code = ?", "pay_channel_code = ?",
                    "(remark LIKE ? OR record_text LIKE ?)", "GROUP BY record_date ORDER BY record_date ASC",
                    "AS expenseCount", "COUNT(*) AS billCount").doesNotContain("LIMIT");
            assertThat(wrapper.getParamNameValuePairs().values()).contains("u1", 0, "FOOD", "WX", "%午餐%",
                    LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 1), LocalDate.of(2024, 2, 29));
            return List.of();
        });
        BillListQuery query = new BillListQuery();
        query.setMonth("2024-02");
        query.setDateEnd("2024-02-29");
        query.setBillType(0);
        query.setCategoryCode("FOOD");
        query.setPayChannelCode("WX");
        query.setKeyword(" 午餐 ");
        var result = statService.daily("u1", query);
        assertThat(result.getDays()).isEmpty();
        assertThat(result.getBillCount()).isZero();
        assertThat(result.getBalance()).isZero();
    }

    @Test
    @DisplayName("趋势统计：无数据时返回 6 个月补零且同比为空")
    void shouldFillZerosWhenNoTrendData() {
        when(billMapper.selectMonthlyTrend(anyString(), any(), any())).thenReturn(List.of());
        when(billMapper.selectMonthStat(anyString(), any(), any())).thenReturn(null);

        StatTrendDTO dto = statService.trend("u1", 6);

        assertThat(dto.getItems()).hasSize(6);
        assertThat(dto.getItems().get(5).getExpense()).isEqualByComparingTo("0");
        assertThat(dto.getExpenseYoy()).isNull();
        assertThat(dto.getIncomeYoy()).isNull();
    }

    @Test
    @DisplayName("趋势统计：环比 =(本月 - 上月) / 上月")
    void shouldCalculateMonthOverMonth() {
        YearMonth current = YearMonth.now();
        when(billMapper.selectMonthlyTrend(anyString(), any(), any())).thenReturn(List.of(
                Map.<String, Object>of("month", DateUtils.formatMonth(current),
                        "income", BigDecimal.ZERO, "expense", new BigDecimal("500.00")),
                Map.<String, Object>of("month", DateUtils.formatMonth(current.minusMonths(1)),
                        "income", BigDecimal.ZERO, "expense", new BigDecimal("400.00"))));
        when(billMapper.selectMonthStat(anyString(), any(), any()))
                .thenReturn(Map.of("income", BigDecimal.ZERO, "expense", BigDecimal.ZERO));

        StatTrendDTO dto = statService.trend("u1", 6);

        assertThat(dto.getItems().get(5).getExpenseMom()).isEqualByComparingTo("0.25");
        assertThat(dto.getItems().get(4).getExpenseMom()).isNull();
    }
}
