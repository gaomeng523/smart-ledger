package com.smartledger.service.impl;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.DateUtils;
import com.smartledger.entity.Bill;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.DictService;
import com.smartledger.service.ExportService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 账单 CSV 导出实现（F-91）。
 * UTF-8 BOM 保证 Excel 直接打开中文不乱码；字段按 RFC 4180 规则转义。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExportServiceImpl implements ExportService {

    /** 单次导出上限，防止一次拉取过多数据 */
    private static final int EXPORT_LIMIT = 10000;
    private static final int BATCH_SIZE = 500;

    private static final String[] HEADERS = {
            "记账日期", "类型", "分类", "支付渠道", "金额", "标签", "备注", "原始输入", "来源"
    };

    private static final Map<Integer, String> SOURCE_TEXT = Map.of(
            1, "文本",
            2, "语音",
            3, "模板",
            4, "导入",
            5, "OCR",
            6, "手动"
    );

    private final BillMapper billMapper;
    private final DictService dictService;

    @Override
    public DateRange resolveRange(String startDate, String endDate) {
        LocalDate today = LocalDate.now();
        LocalDate end = DateUtils.optionalDate(endDate);
        if (end == null || end.isAfter(today)) {
            end = today;
        }
        LocalDate start = DateUtils.optionalDate(startDate);
        DateUtils.checkRange(start, end);
        return new DateRange(start == null ? end.minusYears(1) : start, end);
    }

    @Override
    public void writeBillCsv(String openid, LocalDate start, LocalDate end, OutputStream out) {
        DateUtils.checkRange(start, end);
        DictService.Snapshot dict = dictService.snapshot();

        try {
            // UTF-8 BOM（EF BB BF）：Excel 凭此识别编码，避免中文乱码
            out.write(0xEF);
            out.write(0xBB);
            out.write(0xBF);

            Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
            writer.write(String.join(",", HEADERS));
            writer.write("\r\n");

            // 1. 只读取导出列，以最后一行的日期和主键作为下一批的排他上界。
            Bill cursor = null;
            int written = 0;
            while (written < EXPORT_LIMIT) {
                int limit = Math.min(BATCH_SIZE, EXPORT_LIMIT - written);
                List<Bill> bills = billMapper.selectExportBatch(openid, start, end,
                        cursor == null ? null : cursor.getRecordDate(), cursor == null ? null : cursor.getId(), limit);
                for (Bill bill : bills) {
                    writeRow(writer, bill, dict);
                }
                // 2. 每批写出后即释放明细，达到上限不再额外查询。
                writer.flush();
                written += bills.size();
                if (bills.size() < limit) {
                    break;
                }
                cursor = bills.get(bills.size() - 1);
            }
        } catch (IOException e) {
            log.error("导出账单 CSV 失败", e);
            throw new BizException(ErrorCode.SYSTEM_ERROR, "导出失败，请稍后重试");
        }
    }

    private void writeRow(Writer writer, Bill bill, DictService.Snapshot dict) throws IOException {
        String type = Integer.valueOf(1).equals(bill.getBillType()) ? "收入" : "支出";
        String category = bill.getCategoryCode() == null ? ""
                : dict.categoryNames().getOrDefault(bill.getCategoryCode(), bill.getCategoryCode());
        String channel = bill.getPayChannelCode() == null ? ""
                : dict.channelNames().getOrDefault(bill.getPayChannelCode(), bill.getPayChannelCode());
        String[] columns = {
                bill.getRecordDate() == null ? "" : bill.getRecordDate().toString(),
                type,
                category,
                channel,
                bill.getAmount() == null ? "" : bill.getAmount().toPlainString(),
                bill.getTags() == null ? "" : bill.getTags(),
                bill.getRemark() == null ? "" : bill.getRemark(),
                bill.getRecordText() == null ? "" : bill.getRecordText(),
                SOURCE_TEXT.getOrDefault(bill.getSource() == null ? 0 : bill.getSource(), "其他")
        };
        writer.write(String.join(",", escape(columns)));
        writer.write("\r\n");
    }

    private boolean needsProtection(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ("=+-@\t\r\n".indexOf(c) >= 0) {
                return true;
            }
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c) && c != '\uFEFF') {
                return false;
            }
        }
        return false;
    }

    /**
     * RFC 4180：含逗号、双引号、换行的字段用双引号包裹，内部双引号双写。
     */
    private String[] escape(String[] columns) {
        for (int i = 0; i < columns.length; i++) {
            String value = columns[i];
            // 防 CSV 公式注入：Excel 会把 = + - @ 开头的单元格当公式执行
            if (needsProtection(value)) {
                value = "'" + value;
            }
            if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
                value = "\"" + value.replace("\"", "\"\"") + "\"";
            }
            columns[i] = value;
        }
        return columns;
    }
}
