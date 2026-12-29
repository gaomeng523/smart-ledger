package com.smartledger.controller;

import com.smartledger.common.result.R;
import com.smartledger.common.util.UserContext;
import com.smartledger.dto.request.BillListQuery;
import com.smartledger.dto.response.StatCategoryDTO;
import com.smartledger.dto.response.StatDailyDTO;
import com.smartledger.dto.response.StatMonthDTO;
import com.smartledger.dto.response.StatTrendDTO;
import com.smartledger.service.StatService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 账单统计接口。 */
@RestController
@RequestMapping("/api/bill/stat")
@RequiredArgsConstructor
public class StatController {

    private final StatService statService;

    /** 月度收支统计 */
    @GetMapping("/month")
    public R<StatMonthDTO> statMonth(@RequestParam(required = false) String month) {
        return R.ok(statService.month(UserContext.requireOpenid(), month));
    }

    /** 按日收支及筛选后的月汇总，不受明细分页影响 */
    @GetMapping("/daily")
    public R<StatDailyDTO> statDaily(BillListQuery query) {
        return R.ok(statService.daily(UserContext.requireOpenid(), query));
    }

    /** 分类占比统计 */
    @GetMapping("/category")
    public R<StatCategoryDTO> statCategory(@RequestParam(required = false) String month,
                                          @RequestParam(required = false, defaultValue = "0") Integer billType,
                                          @RequestParam(required = false) String parentCode) {
        return R.ok(statService.category(UserContext.requireOpenid(), month, billType, parentCode));
    }

    /** 近 N 月收支趋势（V3 · F-43）：range 仅允许 6 / 12，默认 6 */
    @GetMapping("/trend")
    public R<StatTrendDTO> statTrend(@RequestParam(required = false, defaultValue = "6") Integer range) {
        return R.ok(statService.trend(UserContext.requireOpenid(), range));
    }
}
