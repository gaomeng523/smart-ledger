package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.User;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 用户表 Mapper。
 */
public interface UserMapper extends BaseMapper<User> {

    /** 鉴权只读取账号状态，避免加载用户资料。 */
    @Select("SELECT status FROM `user` WHERE openid = #{openid}")
    Integer selectStatusByOpenid(@Param("openid") String openid);
}