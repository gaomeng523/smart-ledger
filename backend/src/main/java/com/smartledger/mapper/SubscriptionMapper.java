package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.Subscription;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 周期订阅 Mapper。
 */
public interface SubscriptionMapper extends BaseMapper<Subscription> {

    @Update("UPDATE subscription SET status = #{status}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND deleted = 0")
    int setStatus(@Param("id") Long id, @Param("openid") String openid, @Param("status") int status);

    @Update("UPDATE subscription SET title = #{title}, avg_amount = #{avgAmount}, cycle_days = #{cycleDays}, "
            + "next_date = #{nextDate}, status = #{status}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND deleted = 0")
    int edit(Subscription sub);

    /** 仅原计划仍有效且本账单未消费时推进，避免旧快照覆盖编辑或暂停。 */
    @Update("UPDATE subscription SET avg_amount = ROUND(avg_amount * 0.7 + #{amount} * 0.3, 2), "
            + "next_date = #{nextDate}, sample_count = COALESCE(sample_count, 0) + 1, "
            + "last_bill_id = #{billId}, update_time = NOW() "
            + "WHERE id = #{sub.id} AND openid = #{openid} AND deleted = 0 AND status = 1 "
            + "AND next_date = #{sub.nextDate} AND cycle_days = #{sub.cycleDays} AND avg_amount = #{sub.avgAmount} "
            + "AND (last_bill_id IS NULL OR last_bill_id <> #{billId})")
    int advance(@Param("sub") Subscription sub, @Param("openid") String openid, @Param("billId") Long billId,
                @Param("amount") BigDecimal amount, @Param("nextDate") LocalDate nextDate);

    @Select("SELECT * FROM subscription WHERE openid = #{openid} AND last_bill_id = #{billId} AND deleted = 0 LIMIT 1")
    Subscription findConsumed(@Param("openid") String openid, @Param("billId") Long billId);
}
