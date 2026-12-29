package com.smartledger.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 修改订阅请求（V3）。
 */
@Data
public class SubscriptionUpdateRequest {

    @NotNull(message = "id 不能为空")
    private Long id;

    @Size(max = 64)
    private String title;

    @DecimalMin(value = "0.01", message = "金额必须大于 0")
    @Digits(integer = 8, fraction = 2, message = "金额最多 8 位整数、2 位小数")
    private BigDecimal avgAmount;

    private Integer cycleDays;

    private String nextDate;

    /** 1 正常 0 暂停 */
    @NotNull(message = "状态不能为空")
    @Min(0)
    @Max(1)
    private Integer status;
}
