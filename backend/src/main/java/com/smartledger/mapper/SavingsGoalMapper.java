package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.SavingsGoal;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 心愿储蓄 Mapper。
 */
@Mapper
public interface SavingsGoalMapper extends BaseMapper<SavingsGoal> {

    /** MySQL 单表 SET 从左到右求值，先按原余额计算状态，再变更余额。 */
    @Update("UPDATE savings_goal SET status = CASE WHEN COALESCE(saved_amount, 0) + #{amount} >= target_amount "
            + "THEN 1 ELSE 0 END, saved_amount = COALESCE(saved_amount, 0) + #{amount}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND deleted = 0 AND status != 2 "
            + "AND #{amount} > 0 AND COALESCE(saved_amount, 0) + #{amount} <= 99999999.99")
    int deposit(@Param("id") Long id, @Param("openid") String openid, @Param("amount") BigDecimal amount);

    @Update("UPDATE savings_goal SET status = CASE WHEN COALESCE(saved_amount, 0) - #{amount} >= target_amount "
            + "THEN 1 ELSE 0 END, saved_amount = COALESCE(saved_amount, 0) - #{amount}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND deleted = 0 AND status != 2 "
            + "AND #{amount} > 0 AND COALESCE(saved_amount, 0) >= #{amount}")
    int withdraw(@Param("id") Long id, @Param("openid") String openid, @Param("amount") BigDecimal amount);

    @Update("UPDATE savings_goal SET title = #{title}, icon = #{icon}, target_amount = #{targetAmount}, "
            + "due_date = #{dueDate}, category_code = #{categoryCode}, update_time = NOW(), "
            + "status = CASE WHEN status = 2 THEN 2 WHEN COALESCE(saved_amount, 0) >= #{targetAmount} THEN 1 ELSE 0 END "
            + "WHERE id = #{id} AND openid = #{openid} AND deleted = 0")
    int edit(SavingsGoal goal);
}
