package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.Budget;
import org.apache.ibatis.annotations.Insert;

/**
 * 预算 Mapper。
 */
public interface BudgetMapper extends BaseMapper<Budget> {

    /** 唯一键 (openid, budget_month, category_code) 定位同一预算，插入和更新一步完成。 */
    @Insert("INSERT INTO budget (openid, budget_month, category_code, amount, warn_ratio, status, create_time, update_time) "
            + "VALUES (#{openid}, #{budgetMonth}, #{categoryCode}, #{amount}, #{warnRatio}, 1, NOW(), NOW()) "
            + "ON DUPLICATE KEY UPDATE amount = #{amount}, warn_ratio = #{warnRatio}, update_time = NOW()")
    int upsert(Budget budget);
}
