package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.AliasDict;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 别名词典 Mapper。
 */
public interface AliasDictMapper extends BaseMapper<AliasDict> {

    @Update("UPDATE alias_dict SET hit_count = COALESCE(hit_count, 0) + 1, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status = 1")
    int incrementHit(@Param("id") Long id, @Param("openid") String openid);

    @Update("UPDATE alias_dict SET keyword = #{keyword}, target_type = #{targetType}, target_code = #{targetCode}, "
            + "update_time = NOW() WHERE id = #{id} AND openid = #{openid}")
    int edit(AliasDict alias);
}
