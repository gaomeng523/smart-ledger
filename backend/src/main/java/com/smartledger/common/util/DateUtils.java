package com.smartledger.common.util;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

/**
 * 日期工具。
 */
public final class DateUtils {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("uuuu-MM-dd")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("uuuu-MM")
            .withResolverStyle(ResolverStyle.STRICT);

    private DateUtils() {
    }

    public static String format(LocalDate date) {
        return date == null ? null : date.format(DATE_FMT);
    }

    /** 接口允许省略日期，显式传入时必须是有效日历日期。 */
    public static LocalDate optionalDate(String text) {
        LocalDate value = parseDate(text);
        if (value == null && text != null && !text.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "日期格式应为 yyyy-MM-dd，请检查年月日");
        }
        return value;
    }

    public static void checkRange(LocalDate start, LocalDate end) {
        if (start != null && end != null && start.isAfter(end)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "开始日期不能晚于结束日期");
        }
    }

    /** 模型草稿等允许自行兜底的调用方，日期非法返回 null。 */
    public static LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            String input = text.trim();
            return input.length() == 10 ? LocalDate.parse(input, DATE_FMT) : null;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * 空月份默认当月，非空非法月份明确拒绝。
     */
    public static YearMonth parseMonth(String month) {
        if (month == null || month.isBlank()) {
            return YearMonth.now();
        }
        String input = month.trim();
        if (input.length() != 7) {
            throw new BizException(ErrorCode.PARAM_ERROR, "月份格式应为 yyyy-MM");
        }
        try {
            return YearMonth.parse(input, MONTH_FMT);
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "月份格式应为 yyyy-MM");
        }
    }

    public static String formatMonth(YearMonth month) {
        return month.format(MONTH_FMT);
    }
}