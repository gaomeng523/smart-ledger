package com.smartledger.service;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.response.DictItemDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 写入前校验引用，一律返回字典中的标准编码。 */
@Component
@RequiredArgsConstructor
public class BillReferenceValidator {

    private final DictService dictService;

    public String category(String code, Integer billType) {
        DictItemDTO item = dictService.getCategory(code);
        if (item == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "分类不存在");
        }
        if (billType != null && !billType.equals(item.getBillType())) {
            throw new BizException(ErrorCode.PARAM_ERROR, "分类与收支类型不匹配");
        }
        return item.getCode();
    }

    public String channel(String code) {
        DictItemDTO item = dictService.getChannel(code);
        if (item == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "支付渠道不存在");
        }
        return item.getCode();
    }
}
