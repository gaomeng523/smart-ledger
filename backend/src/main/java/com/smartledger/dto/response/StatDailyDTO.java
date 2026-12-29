package com.smartledger.dto.response;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 当月筛选后的收支汇总，days 仅包含有账单的日期。 */
@Data
public class StatDailyDTO {

    private String month;
    private BigDecimal income = BigDecimal.ZERO;
    private BigDecimal expense = BigDecimal.ZERO;
    private BigDecimal balance;
    private long billCount;
    private long expenseCount;
    private List<Item> days = new ArrayList<>();

    @Data
    public static class Item {
        private String date;
        private BigDecimal income;
        private BigDecimal expense;
        private long billCount;
        private long expenseCount;
    }
}
