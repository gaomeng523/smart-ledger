package com.smartledger.ai.ask;

import com.smartledger.common.util.DateUtils;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.service.DictService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 智能问答 Prompt：第一步让模型产出结构化查询意图，第二步让模型把查询结果转成中文回答。
 *
 * <p>日期区间在服务端算好后直接写进 Prompt，避免模型自己推算「这个月」「上个月」出错。</p>
 */
@Component
@RequiredArgsConstructor
public class AskPromptBuilder {

    private final DictService dictService;

    /**
     * 生成查询意图的 Prompt。
     */
    public String buildIntentPrompt() {
        LocalDate today = LocalDate.now();
        YearMonth current = YearMonth.of(today.getYear(), today.getMonth());

        StringBuilder sb = new StringBuilder();
        sb.append("""
                你是账单查询意图解析器。只输出一个 JSON 对象，不要输出 SQL、用户信息、代码块或解释。
                mode 必填：AGGREGATE 汇总，GROUP 分组排行，COMPARE 两段对比，DETAIL 逐笔明细。
                metric 可选：SUM 总额（默认），COUNT 笔数，AVG 平均，MAX 最大，MIN 最小，
                BALANCE 结余（收入减支出），SUMMARY 同时查总收入、总支出、结余和笔数（仅汇总）。
                billType 为数字，花销用 0，收入用 1，结余、收支总览和不限收支的笔数必须省略。
                ranges 为日期区间数组，每项含 start 和 end（yyyy-MM-dd）。对比必须两段，按提问顺序；
                其他模式最多一段，未指定时间可省略。最近三个月用一个连续区间。
                categoryCodes、payChannelCodes 是编码数组，一级分类会自动包含子类，精确匹配才用 exactCategory=true。
                “除了/不算”设置 excludeCategories=true。keyword 为备注关键词。
                minAmount/maxAmount 是金额下限/上限，填原始金额，默认包含边界，不自行增减金额。
                “超过、大于、高于”用 minAmount 并设置 minExclusive=true；“至少、不低于”只填 minAmount。
                “少于、小于、低于”用 maxAmount 并设置 maxExclusive=true；“至多、不超过”只填 maxAmount。
                例：超过80元且不超过200元的支出有几笔 {"mode":"AGGREGATE","metric":"COUNT","billType":0,"minAmount":80,"minExclusive":true,"maxAmount":200}
                GROUP 必填 groupBy：MONTH、DAY、CATEGORY、PARENT_CATEGORY（一级分类）、CHANNEL。其他模式不要填。
                GROUP 按统计值、DETAIL 按金额排序，direction 为 DESC（默认）或 ASC，limit 为正整数。
                例：最贵一笔支出明细 {"mode":"DETAIL","billType":0,"limit":1}
                例：除了吃饭的支出 {"mode":"AGGREGATE","billType":0,"categoryCodes":["FOOD"],"excludeCategories":true}
                例：两月结余对比 {"mode":"COMPARE","metric":"BALANCE","ranges":[{"start":"2026-02-01","end":"2026-03-01"},{"start":"2026-01-01","end":"2026-02-01"}]}
                示例日期仅说明格式，实际日期严格使用下方区间。
                """);
        sb.append("【今天】").append(DateUtils.format(today)).append('\n');
        sb.append("【时间区间】ranges 中 start 为起点、end 为终点（含首不含尾）：\n");
        appendRange(sb, "本月", current);
        appendRange(sb, "上月", current.minusMonths(1));
        appendRange(sb, "上上月", current.minusMonths(2));
        appendRange(sb, "近三个月", current.minusMonths(2), current.plusMonths(1));
        appendRange(sb, "去年同月", current.minusYears(1));
        sb.append('\n');

        sb.append("【分类】一级分类(编码)：其下二级分类\n").append(categoryText()).append('\n');
        sb.append("【支付渠道】名称(编码)：").append(channelText()).append("\n\n");

        return sb.toString();
    }

    /**
     * 把查询结果转成中文回答的 Prompt。
     */
    public String buildAnswerPrompt(String rowsJson) {
        return "你是记账助手。bucket 是分组值，first 和 second 对应提问顺序，difference 是差额绝对值，count 表示笔数。"
                + "下面是用户问题对应的账单查询结果（JSON 数组），请用一句自然、口语化的中文回答。\n"
                + "要求：\n"
                + "1. 只使用结果里的数字，不要编造，也不要解释查询过程；\n"
                + "2. 金额保留两位小数并带「元」，笔数带「笔」；\n"
                + "3. 结果为空、或所有数值都为 0 时，直接说明这段时间没有相关账单；\n"
                + "4. 不超过 60 字。\n"
                + "查询结果：" + rowsJson + "\n"
                + "只输出 JSON：{\"answer\": \"...\"}";
    }

    private void appendRange(StringBuilder sb, String label, YearMonth month) {
        appendRange(sb, label, month, month.plusMonths(1));
    }

    private void appendRange(StringBuilder sb, String label, YearMonth start, YearMonth end) {
        sb.append("- ").append(label).append("：").append(start.atDay(1))
                .append(" ~ ").append(end.atDay(1)).append('\n');
    }

    private String categoryText() {
        List<DictItemDTO> all = dictService.listCategories();
        Map<String, List<DictItemDTO>> children = all.stream()
                .filter(item -> item.getLevel() != null && item.getLevel() == 2 && item.getParentCode() != null)
                .collect(Collectors.groupingBy(DictItemDTO::getParentCode));

        List<String> lines = new ArrayList<>();
        for (DictItemDTO item : all) {
            if (item.getLevel() != null && item.getLevel() == 2) {
                continue;
            }
            List<DictItemDTO> subs = children.getOrDefault(item.getCode(), List.of());
            String subText = subs.stream()
                    .map(sub -> sub.getName() + "(" + sub.getCode() + ")")
                    .collect(Collectors.joining("、"));
            lines.add("- " + item.getName() + "(" + item.getCode() + ")"
                    + (subText.isEmpty() ? "" : "：" + subText));
        }
        return String.join("\n", lines);
    }

    private String channelText() {
        return dictService.listChannels().stream()
                .map(item -> item.getName() + "(" + item.getCode() + ")")
                .collect(Collectors.joining("、"));
    }
}
