package com.smartledger.service.impl;

import java.util.List;
import java.util.Map;

/** 预算汇总与记账后洞察使用相同的两级分类范围。 */
public final class BudgetCategories {

    private BudgetCategories() {
    }

    public static List<String> covering(String code, Map<String, String> parentOf) {
        String parent = parentOf.get(code);
        return parent == null || parent.isBlank() || parent.equals(code)
                ? List.of(code) : List.of(code, parent);
    }
}
