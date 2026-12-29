package com.smartledger.service.impl;

import com.smartledger.common.constant.CommonConstants;
import com.smartledger.common.enums.BillSourceEnum;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.response.ImportResultDTO;
import com.smartledger.entity.Bill;
import com.smartledger.entity.ImportRecord;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.ImportRecordMapper;
import com.smartledger.service.DictService;
import com.smartledger.service.ImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 账单导入应用服务实现（V2）。
 *
 * <p>支持微信 / 支付宝导出的 CSV，按行解析，失败行记录行号与原因。
 * 同一批次通过 importId 关联，历史无关联记录兼容 {@code imp-{importId}-} 前缀撤销。</p>
 */
@Service
@RequiredArgsConstructor
public class ImportServiceImpl implements ImportService {

    private static final long MAX_FILE_SIZE = 5L * 1024 * 1024;
    private static final int CHUNK_SIZE = 100;
    private static final String REQUEST_ID_PREFIX = "imp-";
    private static final String UNCATEGORIZED_EXPENSE = "EXPENSE_OTHER";
    private static final String UNCATEGORIZED_INCOME = "INCOME_OTHER";

    /** 备注关键词 → 分类编码（简易归类，未命中落「其他」） */
    private static final Map<String, String> CATEGORY_KEYWORDS = new LinkedHashMap<>();

    static {
        CATEGORY_KEYWORDS.put("餐", "FOOD");
        CATEGORY_KEYWORDS.put("饭", "FOOD");
        CATEGORY_KEYWORDS.put("外卖", "FOOD");
        CATEGORY_KEYWORDS.put("美团", "FOOD");
        CATEGORY_KEYWORDS.put("饿了么", "FOOD");
        CATEGORY_KEYWORDS.put("买菜", "FOOD");
        CATEGORY_KEYWORDS.put("超市", "FOOD");
        CATEGORY_KEYWORDS.put("奶茶", "FOOD");
        CATEGORY_KEYWORDS.put("咖啡", "FOOD");
        CATEGORY_KEYWORDS.put("打车", "TRAFFIC");
        CATEGORY_KEYWORDS.put("滴滴", "TRAFFIC");
        CATEGORY_KEYWORDS.put("地铁", "TRAFFIC");
        CATEGORY_KEYWORDS.put("公交", "TRAFFIC");
        CATEGORY_KEYWORDS.put("高铁", "TRAFFIC");
        CATEGORY_KEYWORDS.put("火车", "TRAFFIC");
        CATEGORY_KEYWORDS.put("机票", "TRAFFIC");
        CATEGORY_KEYWORDS.put("加油", "TRAFFIC");
        CATEGORY_KEYWORDS.put("停车", "TRAFFIC");
        CATEGORY_KEYWORDS.put("淘宝", "SHOPPING");
        CATEGORY_KEYWORDS.put("京东", "SHOPPING");
        CATEGORY_KEYWORDS.put("拼多多", "SHOPPING");
        CATEGORY_KEYWORDS.put("购物", "SHOPPING");
        CATEGORY_KEYWORDS.put("房租", "HOUSING");
        CATEGORY_KEYWORDS.put("水电", "HOUSING");
        CATEGORY_KEYWORDS.put("物业", "HOUSING");
        CATEGORY_KEYWORDS.put("燃气", "HOUSING");
        CATEGORY_KEYWORDS.put("电费", "HOUSING");
        CATEGORY_KEYWORDS.put("水费", "HOUSING");
        CATEGORY_KEYWORDS.put("电影", "ENTERTAINMENT");
        CATEGORY_KEYWORDS.put("游戏", "ENTERTAINMENT");
        CATEGORY_KEYWORDS.put("娱乐", "ENTERTAINMENT");
        CATEGORY_KEYWORDS.put("健身", "ENTERTAINMENT");
        CATEGORY_KEYWORDS.put("医院", "MEDICAL");
        CATEGORY_KEYWORDS.put("药", "MEDICAL");
        CATEGORY_KEYWORDS.put("医疗", "MEDICAL");
        CATEGORY_KEYWORDS.put("书", "STUDY");
        CATEGORY_KEYWORDS.put("课程", "STUDY");
        CATEGORY_KEYWORDS.put("学习", "STUDY");
        CATEGORY_KEYWORDS.put("培训", "STUDY");
        CATEGORY_KEYWORDS.put("红包", "SOCIAL");
        CATEGORY_KEYWORDS.put("转账", "SOCIAL");
        CATEGORY_KEYWORDS.put("礼", "SOCIAL");
        CATEGORY_KEYWORDS.put("工资", "SALARY");
        CATEGORY_KEYWORDS.put("报销", "REIMBURSE");
    }

    private final ImportRecordMapper importRecordMapper;
    private final BillMapper billMapper;
    private final DictService dictService;
    private final TransactionTemplate transaction;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ImportResultDTO importBills(String openid, MultipartFile file, String sourceType, boolean dryRun) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "导入文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "导入文件不能超过 5MB");
        }
        String fileName = file.getOriginalFilename();
        if (fileName == null || !fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR);
        }
        String channelCode = resolveChannel(sourceType);

        // 1. 读取、解析与分类均在事务外，预览不登记批次
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new BizException(ErrorCode.IMPORT_FORMAT_ERROR);
        }
        CsvBillParser.Result parsed = CsvBillParser.parse(bytes, channelCode);
        List<Bill> bills = new ArrayList<>();
        for (CsvBillParser.Entry entry : parsed.entries()) {
            bills.add(buildBill(openid, channelCode, entry));
        }
        ImportResultDTO result = new ImportResultDTO();
        result.setTotalCount(parsed.total());
        result.setSuccessCount(bills.size());
        result.setFailCount(parsed.failures().size());
        result.setFailDetail(parsed.failures());
        if (dryRun) {
            return result;
        }

        // 2. 按原始字节计算指纹，在短事务内锁定用户、查重并登记批次
        String hash = sha256(bytes);
        Long id = transaction.execute(status -> register(openid, fileName, channelCode, hash, result));
        result.setImportId(id);

        // 3. 每块账单与进度同事务提交。异常只回滚当前块，不将数据库错误伪装成行解析错误
        try {
            for (int offset = 0; offset < bills.size(); offset += CHUNK_SIZE) {
                int start = offset;
                int end = Math.min(start + CHUNK_SIZE, bills.size());
                transaction.executeWithoutResult(status -> {
                    for (int i = start; i < end; i++) {
                        Bill bill = bills.get(i);
                        bill.setImportId(id);
                        bill.setRequestId(REQUEST_ID_PREFIX + id + "-" + parsed.entries().get(i).line());
                        if (billMapper.insert(bill) != 1) {
                            throw new BizException(ErrorCode.SYSTEM_ERROR, "账单写入失败");
                        }
                    }
                    int state = end < bills.size() ? 0 : (parsed.failures().isEmpty() ? 1 : 2);
                    if (importRecordMapper.progress(id, openid, end, state) != 1) {
                        throw new BizException(ErrorCode.SYSTEM_ERROR, "导入批次状态已变化");
                    }
                });
            }
        } catch (RuntimeException | Error failure) {
            try {
                transaction.executeWithoutResult(status -> importRecordMapper.interrupt(id, openid));
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        return result;
    }

    /** 兜底收敛异常退出时未能提交失败状态的批次。 */
    @Scheduled(cron = "0 37 * * * *")
    public void recoverStalled() {
        importRecordMapper.recoverStalled();
    }

    private Long register(String openid, String name, String source, String hash, ImportResultDTO result) {
        if (importRecordMapper.lockOwner(openid) == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        if (importRecordMapper.findActive(openid, source, hash) != null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "该账单文件已导入，如需重导请先撤销原批次");
        }
        ImportRecord record = new ImportRecord();
        record.setOpenid(openid);
        record.setFileName(name);
        record.setSourceType(source);
        record.setFileSha256(hash);
        record.setStatus(result.getSuccessCount() == 0 ? 2 : 0);
        record.setTotalCount(result.getTotalCount());
        record.setSuccessCount(0);
        record.setFailCount(result.getFailCount());
        record.setFailDetail(serializeFailDetail(result.getFailDetail()));
        if (importRecordMapper.insert(record) != 1 || record.getId() == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "导入批次登记失败");
        }
        return record.getId();
    }

    private String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void rollback(String openid, Long importId) {
        // 1. 串行撤销同一批次，已撤销请求幂等返回
        ImportRecord record = importRecordMapper.lockById(importId);
        if (record == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "导入批次不存在");
        }
        if (!openid.equals(record.getOpenid())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权撤销该批次");
        }
        if (record.getStatus() == 3) {
            return;
        }
        if (record.getStatus() == 0 || importRecordMapper.revoke(importId, openid) != 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "批次处理中或状态已变化");
        }

        // 2. 按批次批量逻辑删除，只有无任何关联行的历史批次才允许走旧前缀
        if (billMapper.countImported(openid, importId) > 0) {
            billMapper.deleteImported(openid, importId);
        } else if (record.getFileSha256() == null) {
            billMapper.deleteLegacyImport(openid, importId);
        }
    }

    // ==================== 解析辅助 ====================

    private Bill buildBill(String openid, String channelCode, CsvBillParser.Entry parsed) {
        Bill bill = new Bill();
        bill.setOpenid(openid);
        bill.setBookId(CommonConstants.DEFAULT_BOOK_ID);
        bill.setAmount(parsed.amount());
        bill.setBillType(parsed.billType());
        bill.setPayChannelCode(channelCode);
        bill.setCategoryCode(resolveCategory(parsed.remark(), parsed.billType()));
        bill.setRemark(parsed.remark());
        bill.setRecordDate(parsed.date());
        bill.setSource(BillSourceEnum.IMPORT.getCode());
        bill.setDeleted(0);
        return bill;
    }

    private String resolveCategory(String remark, int billType) {
        if (StringUtils.hasText(remark)) {
            for (Map.Entry<String, String> entry : CATEGORY_KEYWORDS.entrySet()) {
                if (remark.contains(entry.getKey())) {
                    String code = entry.getValue();
                    var category = dictService.getCategory(code);
                    if (category != null && category.getBillType() == billType) {
                        return code;
                    }
                }
            }
        }
        return billType == 1 ? UNCATEGORIZED_INCOME : UNCATEGORIZED_EXPENSE;
    }

    private String resolveChannel(String sourceType) {
        if (!StringUtils.hasText(sourceType)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "来源类型不能为空");
        }
        String type = sourceType.trim().toUpperCase(Locale.ROOT);
        if (!"WECHAT".equals(type) && !"ALIPAY".equals(type)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "来源类型仅支持 WECHAT / ALIPAY");
        }
        return type;
    }

    private String serializeFailDetail(List<ImportResultDTO.FailItem> failDetail) {
        StringBuilder sb = new StringBuilder();
        for (ImportResultDTO.FailItem item : failDetail) {
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append("第 ").append(item.getLine()).append(" 行：").append(item.getReason());
        }
        String text = sb.toString();
        return text.length() > 2000 ? text.substring(0, 2000) : text;
    }
}
