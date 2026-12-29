package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.client.DeepSeekClient;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.BudgetDTO;
import com.smartledger.dto.response.InsightDTO;
import com.smartledger.entity.Bill;
import com.smartledger.entity.Budget;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.BudgetMapper;
import com.smartledger.service.DictService;
import com.smartledger.service.SubscriptionService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BudgetServiceImplTest {

    @BeforeAll
    static void initBillMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), Bill.class);
    }

    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private final BillMapper bills = mock(BillMapper.class);
    private final BudgetMapper budgets = mock(BudgetMapper.class);
    private final DictService dict = mock(DictService.class);
    private final BudgetServiceImpl service = new BudgetServiceImpl(budgets, bills, dict);
    private final InsightServiceImpl insights = new InsightServiceImpl(bills, service,
            mock(SubscriptionService.class), dict, mock(DeepSeekClient.class), mock(AiProperties.class),
            new ObjectMapper());

    @BeforeEach
    void setUp() {
        when(dict.categoryParentMap()).thenReturn(Map.of("FOOD", "FOOD", "LUNCH", "FOOD", "TEA", "FOOD"));
        when(dict.categoryName("FOOD")).thenReturn("餐饮");
    }

    @Test
    void mergesParentAndChildrenWithoutDoubleCounting() {
        when(budgets.selectList(any())).thenReturn(List.of(budget("FOOD", "0.80"), budget("TEA", "0.50")));
        when(bills.selectCategoryStat("u", 0, START, START.plusMonths(1))).thenReturn(List.of(
                expense("FOOD", "100"), expense("LUNCH", "650"), expense("TEA", "50"), expense("BUS", "80")));
        var dto = service.get("u", "2026-01");
        assertThat(dto.getTotalWarnRatio()).isEqualByComparingTo("0.80");
        assertThat(dto.getTotalUsed()).isEqualByComparingTo("880");
        assertThat(dto.getItems()).extracting(BudgetDTO.Item::getUsed)
                .containsExactly(new BigDecimal("800"), new BigDecimal("50"));

        // 子分类刚记入一分钱，父预算跨过预警线，子预算尚未预警。
        saved("TEA");
        assertThat(insights.afterSave("u", 1L)).singleElement().satisfies(item -> {
            assertThat(item.getType()).isEqualTo("budgetWarn");
            assertThat(item.getTitle()).contains("餐饮");
        });
    }

    @ParameterizedTest
    @CsvSource({
            "599.99, none, none",
            "600.00, budgetWarn, budgetWarn",
            "600.01, budgetWarn, none",
            "999.99, budgetWarn, none",
            "1000.00, budgetWarn, none",
            "1000.01, budgetOver, budgetOver",
            "1000.02, budgetOver, none"
    })
    void totalWarnsAtSavedRatioAndOnlyCrossesOnce(String used, String monthly, String immediate) {
        when(budgets.selectList(any())).thenReturn(List.of(budget("", "0.60")));
        when(bills.selectCategoryStat("u", 0, START, START.plusMonths(1))).thenReturn(List.of(expense("TEA", used)));
        saved("TEA");
        assertThat(service.get("u", "2026-01").getTotalWarnRatio()).isEqualByComparingTo("0.60");
        assertThat(insights.monthInsights("u", "2026-01")).extracting(InsightDTO::getType)
                .containsExactlyElementsOf(expectedTypes(monthly));
        assertThat(insights.afterSave("u", 1L)).extracting(InsightDTO::getType)
                .containsExactlyElementsOf(expectedTypes(immediate));
    }

    private List<String> expectedTypes(String type) {
        return "none".equals(type) ? List.of() : List.of(type);
    }

    private void saved(String code) {
        Bill bill = new Bill();
        bill.setOpenid("u");
        bill.setRecordDate(START);
        bill.setBillType(0);
        bill.setCategoryCode(code);
        bill.setAmount(new BigDecimal("0.01"));
        when(bills.selectById(1L)).thenReturn(bill);
    }

    private Budget budget(String code, String warn) {
        Budget budget = new Budget();
        budget.setCategoryCode(code);
        budget.setAmount(new BigDecimal("1000"));
        budget.setWarnRatio(new BigDecimal(warn));
        return budget;
    }

    private Map<String, Object> expense(String code, String amount) {
        return Map.of("categoryCode", code, "amount", new BigDecimal(amount));
    }
}
