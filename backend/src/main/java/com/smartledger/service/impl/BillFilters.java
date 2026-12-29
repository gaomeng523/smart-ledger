package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.DateUtils;
import com.smartledger.common.util.TagUtils;
import com.smartledger.dto.request.BillListQuery;
import com.smartledger.entity.Bill;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.YearMonth;

/** 明细与日统计共用的用户范围、参数校验和筛选条件。 */
public final class BillFilters {

    private BillFilters() {
    }

    public static void apply(LambdaQueryWrapper<Bill> wrapper, String openid, BillListQuery query, YearMonth month) {
        if (query.getAmountMin() != null && query.getAmountMax() != null
                && query.getAmountMin().compareTo(query.getAmountMax()) > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "金额下限不能大于上限");
        }
        LocalDate dateStart = DateUtils.optionalDate(query.getDateStart());
        LocalDate dateEnd = DateUtils.optionalDate(query.getDateEnd());
        DateUtils.checkRange(dateStart, dateEnd);

        wrapper.eq(Bill::getOpenid, openid);
        // 明细查询日期区间优先于 month，日统计额外限定自然月。
        if (month == null && StringUtils.hasText(query.getMonth())) {
            YearMonth requestedMonth = DateUtils.parseMonth(query.getMonth());
            if (dateStart == null && dateEnd == null) {
                month = requestedMonth;
            }
        }
        if (month != null) {
            wrapper.ge(Bill::getRecordDate, month.atDay(1))
                    .lt(Bill::getRecordDate, month.plusMonths(1).atDay(1));
        }
        if (dateStart != null) {
            wrapper.ge(Bill::getRecordDate, dateStart);
        }
        if (dateEnd != null) {
            wrapper.le(Bill::getRecordDate, dateEnd);
        }
        if (query.getBillType() != null) {
            wrapper.eq(Bill::getBillType, query.getBillType());
        }
        if (StringUtils.hasText(query.getCategoryCode())) {
            wrapper.eq(Bill::getCategoryCode, query.getCategoryCode());
        }
        if (StringUtils.hasText(query.getPayChannelCode())) {
            wrapper.eq(Bill::getPayChannelCode, query.getPayChannelCode());
        }
        if (query.getSource() != null) {
            wrapper.eq(Bill::getSource, query.getSource());
        }
        if (query.getAmountMin() != null) {
            wrapper.ge(Bill::getAmount, query.getAmountMin());
        }
        if (query.getAmountMax() != null) {
            wrapper.le(Bill::getAmount, query.getAmountMax());
        }
        if (StringUtils.hasText(query.getTag())) {
            for (String tag : TagUtils.split(query.getTag())) {
                wrapper.like(Bill::getTags, tag);
            }
        }
        if (StringUtils.hasText(query.getKeyword())) {
            String keyword = query.getKeyword().trim();
            wrapper.and(w -> w.like(Bill::getRemark, keyword).or().like(Bill::getRecordText, keyword));
        }
    }
}
