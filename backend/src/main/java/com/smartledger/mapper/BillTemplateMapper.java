package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.BillTemplate;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 快捷模板 Mapper。
 */
public interface BillTemplateMapper extends BaseMapper<BillTemplate> {

    @Update("UPDATE bill_template SET use_count = COALESCE(use_count, 0) + 1, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid}")
    int incrementUse(@Param("id") Long id, @Param("openid") String openid);

    @Update("UPDATE bill_template SET title = #{title}, amount = #{amount}, bill_type = #{billType}, "
            + "pay_channel_code = #{payChannelCode}, category_code = #{categoryCode}, remark = #{remark}, "
            + "update_time = NOW() WHERE id = #{id} AND openid = #{openid}")
    int edit(BillTemplate template);
}
