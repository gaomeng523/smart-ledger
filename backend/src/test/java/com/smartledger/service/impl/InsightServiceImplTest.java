package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.InsightDTO;
import com.smartledger.entity.Bill;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.BudgetService;
import com.smartledger.service.DictService;
import com.smartledger.service.SubscriptionService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InsightServiceImplTest {

    @BeforeAll
    static void initBillMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), Bill.class);
    }

    private final BillMapper bills = mock(BillMapper.class);
    private final InsightServiceImpl service = spy(new InsightServiceImpl(bills, mock(BudgetService.class),
            mock(SubscriptionService.class), mock(DictService.class), null, mock(AiProperties.class), null));

    @Test
    void weekComparisonUsesSingleAggregate() {
        var monday = LocalDate.of(2024, 1, 1);
        when(bills.selectById(1L)).thenReturn(expense(100));
        when(bills.selectWeekExpenses("u", "FOOD", monday.minusWeeks(1), monday, monday.plusWeeks(1)))
                .thenReturn(Map.of("thisWeek", 100, "lastWeek", 40));
        assertThat(service.afterSave("u", 1L)).extracting(InsightDTO::getType).contains("weekSurge");
        verify(bills).selectWeekExpenses(any(), any(), any(), any(), any());
        // 仅剩单笔离群检测需要历史明细。
        verify(bills).selectList(any());
    }

    @Test
    void historicalBaselineEndsAtMonthEndAndSortsCategoryOnce() {
        List<List<Object>> params = new ArrayList<>();
        when(bills.selectList(any())).thenAnswer(call -> {
            LambdaQueryWrapper<Bill> wrapper = call.getArgument(0);
            wrapper.getSqlSegment();
            params.add(new ArrayList<>(wrapper.getParamNameValuePairs().values()));
            return switch (params.size()) {
                case 1 -> List.of(expense(100), expense(150));
                case 2 -> List.of();
                default -> List.of(expense(10), expense(10), expense(20), expense(20), expense(100), expense(150));
            };
        });
        var result = service.monthInsights("u", "2024-01");
        assertThat(result).filteredOn(item -> item.getType().equals("bigBill"))
                .singleElement().satisfies(item -> assertThat(item.getBody()).contains("150"));
        verify(service).median(anyList());
        LocalDate end = LocalDate.of(2024, 2, 1);
        assertThat(params.get(2)).contains(end.minusDays(90), end);
    }

    private Bill expense(int amount) {
        Bill bill = new Bill();
        bill.setOpenid("u");
        bill.setBillType(0);
        bill.setCategoryCode("FOOD");
        bill.setRecordDate(LocalDate.of(2024, 1, 3));
        bill.setAmount(BigDecimal.valueOf(amount));
        return bill;
    }
}
