package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartledger.entity.AliasDict;
import com.smartledger.entity.Bill;
import com.smartledger.entity.BillTemplate;
import com.smartledger.entity.ImportRecord;
import com.smartledger.mapper.AliasDictMapper;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.BillTemplateMapper;
import com.smartledger.mapper.ImportRecordMapper;
import com.smartledger.service.UserDataResetHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 逻辑删除账单，清除模板、别名和导入批次。 */
@Component
@Order(10)
@RequiredArgsConstructor
public class BillDataResetHandler implements UserDataResetHandler {

    private final BillMapper billMapper;
    private final BillTemplateMapper billTemplateMapper;
    private final AliasDictMapper aliasDictMapper;
    private final ImportRecordMapper importRecordMapper;

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void reset(String openid) {
        billMapper.delete(new LambdaQueryWrapper<Bill>().eq(Bill::getOpenid, openid));
        billTemplateMapper.delete(new LambdaQueryWrapper<BillTemplate>().eq(BillTemplate::getOpenid, openid));
        aliasDictMapper.delete(new LambdaQueryWrapper<AliasDict>().eq(AliasDict::getOpenid, openid));
        importRecordMapper.delete(new LambdaQueryWrapper<ImportRecord>().eq(ImportRecord::getOpenid, openid));
    }
}
