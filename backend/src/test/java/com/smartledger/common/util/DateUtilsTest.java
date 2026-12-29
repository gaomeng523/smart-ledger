package com.smartledger.common.util;

import com.smartledger.common.exception.BizException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DateUtilsTest {

    @Test
    void acceptsLeapDayAndDefaultsOnlyEmptyMonths() {
        assertThat(DateUtils.parseDate("2024-02-29")).isEqualTo(LocalDate.of(2024, 2, 29));
        assertThat(DateUtils.parseMonth(" 2024-02 ")).isEqualTo(YearMonth.of(2024, 2));
        assertThat(DateUtils.parseMonth(" ")).isEqualTo(YearMonth.now());
        assertThat(DateUtils.parseMonth(null)).isEqualTo(YearMonth.now());
        assertThat(DateUtils.optionalDate("")).isNull();
    }

    @Test
    void invalidCalendarInputIsNeverAdjusted() {
        for (String date : new String[]{"2026-02-31", "2026-02-29", "2026-04-31", "2026-2-01"}) {
            assertThat(DateUtils.parseDate(date)).isNull();
            assertThatThrownBy(() -> DateUtils.optionalDate(date)).isInstanceOf(BizException.class);
        }
        for (String month : new String[]{"2026-00", "2026-13", "2026-2", "2026-02-01"}) {
            assertThatThrownBy(() -> DateUtils.parseMonth(month)).isInstanceOf(BizException.class);
        }
    }
}
