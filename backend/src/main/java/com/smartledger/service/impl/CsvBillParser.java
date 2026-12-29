package com.smartledger.service.impl;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.response.ImportResultDTO;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 微信与支付宝账单解析。仅处理文件内容，不在这里调用数据库。 */
final class CsvBillParser {

    private static final int MAX_ROWS = 5000;
    private static final Pattern AMOUNT = Pattern.compile(
            "\\+?[¥￥]?\\s*(?:\\d{1,8}|\\d{1,3}(?:,\\d{3}){1,2})(?:\\.\\d{1,2})?元?");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-M-d")
            .withResolverStyle(ResolverStyle.STRICT);

    record Entry(int line, LocalDate date, BigDecimal amount, int billType, String remark) {
    }

    record Result(List<Entry> entries, List<ImportResultDTO.FailItem> failures) {
        int total() {
            return entries.size() + failures.size();
        }
    }

    private record Row(int line, List<String> fields) {
        String get(int index) {
            return index < 0 || index >= fields.size() ? "" : fields.get(index).trim();
        }
    }

    /** CSV 表头列映射。微信的交易类型与收支方向是两个独立字段。 */
    private record Columns(int date, int amount, int direction, int remark) {
        static Columns resolve(Row header, String source) {
            boolean wechat = "WECHAT".equals(source);
            int date = wechat ? find(header, "交易时间", "交易日期", "日期")
                    : find(header, "交易时间", "交易创建时间", "交易日期", "付款时间", "日期");
            int amount = wechat ? find(header, "金额(元)", "金额（元）", "金额")
                    : find(header, "金额", "金额（元）", "金额(元)", "交易金额(元)");
            int direction = find(header, "收/支", "收支", "收支类型", "收支方向");
            int remark = wechat ? find(header, "商品", "商品说明", "备注", "交易对方")
                    : find(header, "商品说明", "商品名称", "商品", "备注", "交易对方");
            return date < 0 || amount < 0 || direction < 0 ? null : new Columns(date, amount, direction, remark);
        }

        private static int find(Row row, String... names) {
            for (String name : names) {
                for (int i = 0; i < row.fields.size(); i++) {
                    if (name.equals(row.get(i))) {
                        return i;
                    }
                }
            }
            return -1;
        }
    }

    private CsvBillParser() {
    }

    static Result parse(byte[] bytes, String source) {
        // 1. 允许导出文件在表头前带说明行，以精确列名识别首行
        Columns columns = null;
        Result result = new Result(new ArrayList<>(), new ArrayList<>());
        for (Row row : rows(decode(bytes))) {
            if (columns == null) {
                columns = Columns.resolve(row, source);
                continue;
            }
            if (result.total() >= MAX_ROWS) {
                throw new BizException(ErrorCode.PARAM_ERROR, "单次最多导入 5000 行，请拆分文件");
            }
            // 2. 只把明确的行级业务校验错误纳入失败明细
            try {
                result.entries.add(parseRow(row, columns));
            } catch (BizException e) {
                result.failures.add(new ImportResultDTO.FailItem(row.line, e.getMessage()));
            }
        }
        if (columns == null || result.total() == 0) {
            throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR, "缺少账单数据或交易时间、金额、收支方向列");
        }
        return result;
    }

    private static Entry parseRow(Row row, Columns columns) {
        int type = switch (row.get(columns.direction)) {
            case "收入" -> 1;
            case "支出" -> 0;
            case "不计收支", "/" -> throw new BizException(ErrorCode.PARAM_ERROR, "不计收支，未入账");
            default -> throw new BizException(ErrorCode.PARAM_ERROR, "无法识别收支方向");
        };
        String raw = row.get(columns.amount);
        if (!AMOUNT.matcher(raw).matches()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "金额应为正数且最多保留两位小数");
        }
        BigDecimal amount = new BigDecimal(raw.replaceAll("[¥￥元,\\s]", ""));
        if (amount.signum() <= 0 || amount.compareTo(new BigDecimal("99999999.99")) > 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "金额须在 0.01 至 99999999.99 之间");
        }
        String date = row.get(columns.date).split("[ T]", 2)[0].replace('/', '-')
                .replace('年', '-').replace('月', '-').replace("日", "");
        String remark = row.get(columns.remark);
        try {
            LocalDate day = LocalDate.parse(date, DATE);
            if (day.getYear() < 1000 || day.getYear() > 9999) {
                throw new BizException(ErrorCode.PARAM_ERROR, "日期超出范围");
            }
            return new Entry(row.line, day, amount, type, remark.substring(0, Math.min(255, remark.length())));
        } catch (DateTimeParseException e) {
            throw new BizException(ErrorCode.PARAM_ERROR, "日期格式非法");
        }
    }

    private static String decode(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        } catch (CharacterCodingException e) {
            try {
                return Charset.forName("GBK").newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException invalid) {
                throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR, "文件编码应为 UTF-8 或 GBK");
            }
        }
    }

    /** 按 RFC 4180 逐字符消费，保留引号内换行，并记录每条记录起始物理行号。 */
    private static List<Row> rows(String text) {
        List<Row> rows = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean closed = false;
        int line = 1;
        int start = 1;
        for (int i = 0; i <= text.length(); i++) {
            char c = i == text.length() ? '\n' : text.charAt(i);
            if (c == '\r' || c == '\n') {
                boolean crlf = c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n';
                if (quoted) {
                    field.append(c);
                    if (crlf) {
                        field.append('\n');
                    }
                } else {
                    fields.add(field.toString());
                    if (fields.stream().anyMatch(value -> !value.isBlank())) {
                        rows.add(new Row(start, fields));
                    }
                    fields = new ArrayList<>();
                    field.setLength(0);
                    closed = false;
                    start = line + 1;
                }
                i += crlf ? 1 : 0;
                line++;
            } else if (quoted) {
                if (c != '"') {
                    field.append(c);
                } else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else {
                    quoted = false;
                    closed = true;
                }
            } else if (c == ',') {
                fields.add(field.toString());
                field.setLength(0);
                closed = false;
            } else if (c == '"' && field.isEmpty() && !closed) {
                quoted = true;
            } else if (closed || c == '"') {
                throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR, "第 " + line + " 行引号格式非法");
            } else {
                field.append(c);
            }
            if (fields.size() > 256 || rows.size() > MAX_ROWS + 100) {
                throw new BizException(ErrorCode.PARAM_ERROR, "导入文件行数或列数超限，请拆分文件");
            }
        }
        if (quoted) {
            throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR, "第 " + start + " 行引号未闭合");
        }
        return rows;
    }
}
