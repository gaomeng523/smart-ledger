package com.smartledger.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.client.DeepSeekClient;
import com.smartledger.config.AiProperties;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.AiParseLogService;
import com.smartledger.service.DictService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReportServiceImplTest {

    @ParameterizedTest
    @CsvSource({"30.01, 2, 15.01", "0, 0, 0"})
    void averageUsesOnlyExpenseCount(BigDecimal expense, int expenseCount, BigDecimal expected) {
        BillMapper bills = mock(BillMapper.class);
        ReportServiceImpl service = new ReportServiceImpl(bills, mock(DictService.class),
                mock(DeepSeekClient.class), mock(AiProperties.class), mock(AiParseLogService.class),
                new ObjectMapper());
        when(bills.selectMonthStat("u", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1)))
                .thenReturn(Map.of("income", 100, "expense", expense, "expenseCount", expenseCount, "billCount", 4));

        var stats = service.month("u", "2026-01").getStats();
        assertThat(stats.getBillCount()).isEqualTo(4);
        assertThat(stats.getAvgExpense()).isEqualByComparingTo(expected);
    }
}
