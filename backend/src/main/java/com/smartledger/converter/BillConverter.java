package com.smartledger.converter;

import com.smartledger.common.util.DateUtils;
import com.smartledger.common.util.TagUtils;
import com.smartledger.dto.response.BillDTO;
import com.smartledger.entity.Bill;
import com.smartledger.service.DictService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 账单实体与 DTO 转换。
 */
@Component
@RequiredArgsConstructor
public class BillConverter {

    private final DictService dictService;

    /**
     * @param withDetail 是否携带原始输入文本（仅详情接口需要）
     */
    public BillDTO toDTO(Bill bill, boolean withDetail) {
        if (bill == null) {
            return null;
        }
        return convert(bill, withDetail, dictService.snapshot());
    }

    /** 同一页明细共用一份字典，避免逐条访问缓存。 */
    public List<BillDTO> toDTOList(List<Bill> bills) {
        if (bills.isEmpty()) {
            return List.of();
        }
        DictService.Snapshot snapshot = dictService.snapshot();
        return bills.stream().map(bill -> convert(bill, false, snapshot)).toList();
    }

    private BillDTO convert(Bill bill, boolean withDetail, DictService.Snapshot snapshot) {
        BillDTO dto = new BillDTO();
        dto.setBillId(bill.getId());
        dto.setAmount(bill.getAmount());
        dto.setBillType(bill.getBillType());
        dto.setPayChannelCode(bill.getPayChannelCode());
        dto.setPayChannelName(bill.getPayChannelCode() == null ? null
                : snapshot.channelNames().getOrDefault(bill.getPayChannelCode(), bill.getPayChannelCode()));
        dto.setCategoryCode(bill.getCategoryCode());
        dto.setCategoryName(bill.getCategoryCode() == null ? null
                : snapshot.categoryNames().getOrDefault(bill.getCategoryCode(), bill.getCategoryCode()));
        dto.setRecordDate(DateUtils.format(bill.getRecordDate()));
        dto.setRemark(bill.getRemark());
        dto.setSource(bill.getSource());
        dto.setConfidence(bill.getConfidence());
        dto.setTags(TagUtils.split(bill.getTags()));
        dto.setImageUrl(bill.getImageUrl());
        dto.setCreateTime(bill.getCreateTime());
        dto.setUpdateTime(bill.getUpdateTime());
        if (withDetail) {
            dto.setRecordText(bill.getRecordText());
        }
        return dto;
    }
}