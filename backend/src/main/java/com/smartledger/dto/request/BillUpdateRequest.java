package com.smartledger.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 修改账单请求（仅传入需要修改的字段）。
 */
@Data
public class BillUpdateRequest {

    @NotNull(message = "billId 不能为空")
    private Long billId;

    @DecimalMin("0.01")
    @Digits(integer = 8, fraction = 2)
    private BigDecimal amount;

    @Min(0)
    @Max(1)
    private Integer billType;

    private String payChannelCode;

    private String categoryCode;

    private String recordDate;

    @Size(max = 255)
    private String remark;

    @Size(max = 500)
    private String recordText;

    @Min(1)
    @Max(6)
    private Integer source;

    @DecimalMin("0")
    @DecimalMax("1")
    private BigDecimal confidence;

    /** 标签（最多 5 个，单个 ≤ 12 字），V2；传空数组表示清空标签 */
    private java.util.List<String> tags;

    /** 账单图片 URL（拍照记账），V3 阶段二；传空字符串表示清空图片 */
    @Size(max = 255)
    private String imageUrl;
}