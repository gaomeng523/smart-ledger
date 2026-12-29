package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.DateUtils;
import com.smartledger.dto.request.BudgetSaveRequest;
import com.smartledger.dto.response.BudgetDTO;
import com.smartledger.entity.Budget;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.BudgetMapper;
import com.smartledger.service.BudgetService;
import com.smartledger.service.DictService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.smartledger.common.util.AggregateValues.toDecimal;

/**
 * 预算应用服务实现。已用金额按「record_date 落在本月、bill_type=0」聚合。
 */
@Service
@RequiredArgsConstructor
public class BudgetServiceImpl implements BudgetService {

    private static final BigDecimal MIN_WARN_RATIO = new BigDecimal("0.50");
    private static final BigDecimal MAX_WARN_RATIO = new BigDecimal("1.00");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final String TOTAL_CATEGORY = "";

    private final BudgetMapper budgetMapper;
    private final BillMapper billMapper;
    private final DictService dictService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BudgetDTO save(String openid, BudgetSaveRequest request) {
        String month = normalizeMonth(request.getBudgetMonth());
        String categoryCode = request.getCategoryCode() == null ? TOTAL_CATEGORY : request.getCategoryCode().trim();
        if (StringUtils.hasText(categoryCode) && dictService.getCategory(categoryCode) == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "分类不存在: " + categoryCode);
        }
        BigDecimal warnRatio = normalizeWarnRatio(request.getWarnRatio());

        Budget budget = new Budget();
        budget.setOpenid(openid);
        budget.setBudgetMonth(month);
        budget.setCategoryCode(categoryCode);
        budget.setAmount(request.getAmount());
        budget.setWarnRatio(warnRatio);
        // MySQL 返回 1 表示插入、2 表示更新、0 表示值未改变
        int rows = budgetMapper.upsert(budget);
        if (rows < 0 || rows > 2) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "预算保存失败");
        }
        return get(openid, month);
    }

    @Override
    public BudgetDTO get(String openid, String month) {
        String targetMonth = normalizeMonth(month);
        YearMonth yearMonth = DateUtils.parseMonth(targetMonth);
        LocalDate start = yearMonth.atDay(1);
        LocalDate end = start.plusMonths(1);

        List<Budget> budgets = budgetMapper.selectList(new LambdaQueryWrapper<Budget>()
                .eq(Budget::getOpenid, openid)
                .eq(Budget::getBudgetMonth, targetMonth)
                .eq(Budget::getStatus, 1));

        BudgetDTO dto = new BudgetDTO();
        BigDecimal totalBudget = BigDecimal.ZERO;
        for (Budget budget : budgets) {
            if (TOTAL_CATEGORY.equals(budget.getCategoryCode())) {
                totalBudget = budget.getAmount();
                dto.setTotalWarnRatio(normalizeWarnRatio(budget.getWarnRatio()));
            }
        }

        // 1. 每笔支出同时计入本级和父级预算，总支出只累计一次。
        Map<String, String> parentOf = dictService.categoryParentMap();
        Map<String, BigDecimal> usedByCategory = new HashMap<>();
        BigDecimal totalUsed = BigDecimal.ZERO;
        for (Map<String, Object> row : billMapper.selectCategoryStat(openid, 0, start, end)) {
            String code = String.valueOf(row.get("categoryCode"));
            BigDecimal amount = toDecimal(row.get("amount"));
            for (String budgetCode : BudgetCategories.covering(code, parentOf)) {
                usedByCategory.merge(budgetCode, amount, BigDecimal::add);
            }
            totalUsed = totalUsed.add(amount);
        }

        // 2. 总预算和分类预算各自使用保存的预警比例。
        dto.setMonth(targetMonth);
        dto.setTotalBudget(totalBudget);
        dto.setTotalUsed(totalUsed);
        dto.setTotalRemain(totalBudget.subtract(totalUsed));
        dto.setUsedRatio(ratio(totalUsed, totalBudget));

        for (Budget budget : budgets) {
            String code = budget.getCategoryCode();
            if (TOTAL_CATEGORY.equals(code)) {
                continue;
            }
            BigDecimal used = usedByCategory.getOrDefault(code, BigDecimal.ZERO);
            BudgetDTO.Item item = new BudgetDTO.Item();
            item.setBudgetId(budget.getId());
            item.setCategoryCode(code);
            item.setCategoryName(dictService.categoryName(code));
            item.setAmount(budget.getAmount());
            item.setUsed(used);
            item.setRemain(budget.getAmount().subtract(used));
            item.setUsedRatio(ratio(used, budget.getAmount()));
            item.setWarnRatio(normalizeWarnRatio(budget.getWarnRatio()));
            dto.getItems().add(item);
        }
        return dto;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(String openid, Long budgetId) {
        Budget budget = budgetMapper.selectById(budgetId);
        if (budget == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "预算不存在");
        }
        if (!openid.equals(budget.getOpenid())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该预算");
        }
        if (budgetMapper.delete(new LambdaQueryWrapper<Budget>()
                .eq(Budget::getId, budgetId).eq(Budget::getOpenid, openid)) != 1) {
            throw new BizException(ErrorCode.NOT_FOUND, "预算不存在");
        }
    }

    private String normalizeMonth(String month) {
        return DateUtils.formatMonth(DateUtils.parseMonth(month));
    }

    private BigDecimal normalizeWarnRatio(BigDecimal warnRatio) {
        if (warnRatio == null) {
            return BudgetDTO.DEFAULT_WARN_RATIO;
        }
        if (warnRatio.compareTo(MIN_WARN_RATIO) < 0) {
            return MIN_WARN_RATIO;
        }
        if (warnRatio.compareTo(MAX_WARN_RATIO) > 0) {
            return MAX_WARN_RATIO;
        }
        return warnRatio;
    }

    private BigDecimal ratio(BigDecimal used, BigDecimal total) {
        if (total == null || total.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        return used.multiply(HUNDRED).divide(total, 2, RoundingMode.HALF_UP)
                .divide(HUNDRED, 4, RoundingMode.HALF_UP);
    }
}
