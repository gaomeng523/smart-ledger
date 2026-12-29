package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartledger.entity.AiParseLog;
import com.smartledger.mapper.AiParseLogMapper;
import com.smartledger.service.UserDataResetHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 清除解析及问答日志。 */
@Component
@Order(30)
@RequiredArgsConstructor
public class AiDataResetHandler implements UserDataResetHandler {

    private final AiParseLogMapper aiParseLogMapper;

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void reset(String openid) {
        aiParseLogMapper.delete(new LambdaQueryWrapper<AiParseLog>().eq(AiParseLog::getOpenid, openid));
    }
}
