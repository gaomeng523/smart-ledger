package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.smartledger.common.constant.CommonConstants;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.result.PageResult;
import com.smartledger.common.util.DateUtils;
import com.smartledger.common.util.TagUtils;
import com.smartledger.converter.BillConverter;
import com.smartledger.dto.request.BillListQuery;
import com.smartledger.dto.request.BillSaveRequest;
import com.smartledger.dto.request.BillUpdateRequest;
import com.smartledger.dto.response.BillDTO;
import com.smartledger.dto.response.DuplicateResultDTO;
import com.smartledger.dto.response.InsightDTO;
import com.smartledger.dto.response.SaveResultDTO;
import com.smartledger.entity.Bill;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.BillReferenceValidator;
import com.smartledger.service.BillService;
import com.smartledger.service.DictService;
import com.smartledger.service.ImageStorageService;
import com.smartledger.service.InsightService;
import com.smartledger.service.SubscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 账单应用服务实现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillServiceImpl implements BillService {

    /** 疑似重复识别窗口：记账日期相差 ≤ 3 天（见《04》§4.6） */
    private static final int DUPLICATE_WINDOW_DAYS = 3;
    private static final int DUPLICATE_CANDIDATE_LIMIT = 5;
    private static final int TAG_SUGGEST_LIMIT = 20;

    private final BillMapper billMapper;
    private final DictService dictService;
    private final BillReferenceValidator references;
    private final BillConverter billConverter;
    private final InsightService insightService;
    private final ImageStorageService imageStorageService;
    private final SubscriptionService subscriptionService;
    private final TransactionTemplate transaction;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SaveResultDTO save(String openid, BillSaveRequest request) {
        // 1. 幂等：历史账单即使已删除也不重新入库
        Bill existed = billMapper.findByRequestId(openid, request.getRequestId());
        if (existed != null) {
            return new SaveResultDTO(existed.getId(), true, List.of());
        }

        // 2. 核心事务完成回滚后再回读并发写入者，避免复用旧读视图
        Bill bill;
        try {
            bill = transaction.execute(status -> saveCore(openid, request));
        } catch (DuplicateKeyException e) {
            existed = billMapper.findByRequestId(openid, request.getRequestId());
            if (existed == null) {
                throw e;
            }
            return new SaveResultDTO(existed.getId(), true, List.of());
        }

        // 3. 提交后独立推进订阅，失败不影响已保存账单
        try {
            subscriptionService.consumeBill(openid, bill);
        } catch (Exception e) {
            log.warn("续费推进失败 billId={}: {}", bill.getId(), e.getClass().getSimpleName());
        }

        // 4. 后置洞察：订阅续费匹配、离群/周环比/预算提示。任何异常都不影响记账主流程
        List<InsightDTO> insights = List.of();
        try {
            insights = insightService.afterSave(openid, bill.getId());
        } catch (Exception e) {
            log.warn("记账后洞察计算失败 billId={}: {}", bill.getId(), e.getClass().getSimpleName());
        }
        return new SaveResultDTO(bill.getId(), false, insights);
    }

    private Bill saveCore(String openid, BillSaveRequest request) {
        // 1. 字典校验
        int billType = request.getBillType() == null ? 0 : request.getBillType();
        String channel = references.channel(request.getPayChannelCode());
        String category = references.category(request.getCategoryCode(), billType);

        // 2. 日期与标签
        LocalDate recordDate = DateUtils.parseDate(request.getRecordDate());
        if (recordDate == null) {
            throw new BizException(ErrorCode.PARAM_ERROR, "记账日期格式应为 yyyy-MM-dd");
        }
        String tags = TagUtils.normalizeToStorage(request.getTags());

        // 3. 疑似重复校验（前端二次确认后 force=true 跳过）
        if (!Boolean.TRUE.equals(request.getForce())) {
            List<Bill> candidates = findDuplicates(openid, request, recordDate, channel, category);
            if (!candidates.isEmpty()) {
                throw new BizException(ErrorCode.DUPLICATE_BILL,
                        "存在疑似重复的账单，确认是否继续保存", buildDuplicateResult(candidates));
            }
        }

        // 4. 落库并绑定图片
        Bill bill = new Bill();
        bill.setOpenid(openid);
        bill.setBookId(CommonConstants.DEFAULT_BOOK_ID);
        bill.setAmount(request.getAmount());
        bill.setBillType(billType);
        bill.setPayChannelCode(channel);
        bill.setCategoryCode(category);
        bill.setRecordText(request.getRecordText());
        bill.setRemark(request.getRemark());
        bill.setRecordDate(recordDate);
        bill.setSource(request.getSource() == null ? 1 : request.getSource());
        bill.setConfidence(request.getConfidence());
        bill.setTags(tags);
        bill.setImageUrl(StringUtils.hasText(request.getImageUrl()) ? request.getImageUrl() : null);
        bill.setRequestId(request.getRequestId());
        bill.setDeleted(0);
        if (billMapper.insert(bill) != 1 || bill.getId() == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "账单保存失败");
        }
        if (bill.getImageUrl() != null) {
            imageStorageService.bind(openid, bill.getImageUrl(), bill.getId());
        }

        return bill;
    }

    @Override
    public PageResult<BillDTO> page(String openid, BillListQuery query) {
        long pageNo = query.getPage() == null || query.getPage() < 1 ? 1 : query.getPage();
        long size = query.getSize() == null || query.getSize() < 1 ? 20 : Math.min(query.getSize(), 100);

        LambdaQueryWrapper<Bill> wrapper = new LambdaQueryWrapper<>();
        BillFilters.apply(wrapper, openid, query, null);
        wrapper.orderByDesc(Bill::getRecordDate).orderByDesc(Bill::getId);

        Page<Bill> page = billMapper.selectPage(new Page<>(pageNo, size), wrapper);
        List<BillDTO> records = billConverter.toDTOList(page.getRecords());
        return PageResult.of(page, records);
    }

    @Override
    public BillDTO detail(String openid, Long billId) {
        Bill bill = requireOwnedBill(openid, billId, false);
        return billConverter.toDTO(bill, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void update(String openid, BillUpdateRequest request) {
        // 1. 锁定当前账单，避免并发修改时使用过期的图片地址
        Bill bill = requireOwnedBill(openid, request.getBillId(), true);

        // 2. 对合并后的分类与收支方向校验，避免仅修改方向时产生不一致
        Integer type = request.getBillType() == null ? bill.getBillType() : request.getBillType();
        String code = request.getCategoryCode() == null ? bill.getCategoryCode() : request.getCategoryCode();
        String category = references.category(code, type);
        String channel = request.getPayChannelCode() == null ? null : references.channel(request.getPayChannelCode());
        if (request.getAmount() != null && request.getAmount().signum() <= 0) {
            throw new BizException(ErrorCode.PARAM_ERROR, "金额必须大于 0");
        }

        // 3. 仅写入显式提交的字段，空数组和空字符串允许清空
        LambdaUpdateWrapper<Bill> patch = new LambdaUpdateWrapper<Bill>()
                .eq(Bill::getId, bill.getId()).eq(Bill::getOpenid, openid).eq(Bill::getDeleted, 0)
                .set(Bill::getUpdateTime, LocalDateTime.now())
                .set(request.getAmount() != null, Bill::getAmount, request.getAmount())
                .set(request.getBillType() != null, Bill::getBillType, type)
                .set(request.getCategoryCode() != null, Bill::getCategoryCode, category)
                .set(request.getPayChannelCode() != null, Bill::getPayChannelCode, channel)
                .set(request.getSource() != null, Bill::getSource, request.getSource())
                .set(request.getConfidence() != null, Bill::getConfidence, request.getConfidence())
                .set(request.getRecordText() != null, Bill::getRecordText, request.getRecordText())
                .set(request.getRemark() != null, Bill::getRemark,
                        StringUtils.hasText(request.getRemark()) ? request.getRemark() : null)
                .set(request.getTags() != null, Bill::getTags, TagUtils.normalizeToStorage(request.getTags()));
        if (request.getRecordDate() != null) {
            LocalDate date = DateUtils.parseDate(request.getRecordDate());
            if (date == null || !DateUtils.format(date).equals(request.getRecordDate().trim())) {
                throw new BizException(ErrorCode.PARAM_ERROR, "记账日期格式应为 yyyy-MM-dd");
            }
            patch.set(Bill::getRecordDate, date);
        }

        // 4. 先校验并绑定新图，再解除旧图。未传图片字段时保留原图
        if (request.getImageUrl() != null) {
            String imageUrl = request.getImageUrl().isBlank() ? null : request.getImageUrl().trim();
            if (imageUrl != null) {
                imageStorageService.bind(openid, imageUrl, bill.getId());
            }
            if (!Objects.equals(imageUrl, bill.getImageUrl())) {
                imageStorageService.unbind(openid, bill.getImageUrl(), bill.getId());
            }
            patch.set(Bill::getImageUrl, imageUrl);
        }
        if (billMapper.update(null, patch) != 1) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(String openid, Long billId) {
        Bill bill = requireOwnedBill(openid, billId, true);
        if (billMapper.delete(new LambdaQueryWrapper<Bill>()
                .eq(Bill::getId, billId).eq(Bill::getOpenid, openid)) != 1) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        imageStorageService.unbind(openid, bill.getImageUrl(), billId);
    }

    @Override
    public List<String> tagSuggest(String openid) {
        Map<String, Integer> frequency = new HashMap<>();
        for (String stored : billMapper.selectTagStrings(openid)) {
            for (String tag : TagUtils.split(stored)) {
                frequency.merge(tag, 1, Integer::sum);
            }
        }
        return frequency.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(TAG_SUGGEST_LIMIT)
                .map(Map.Entry::getKey)
                .toList();
    }

    private Bill requireOwnedBill(String openid, Long billId, boolean lock) {
        Bill bill = lock ? billMapper.lockById(billId) : billMapper.selectById(billId);
        if (bill == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "账单不存在");
        }
        if (!openid.equals(bill.getOpenid())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权操作该账单");
        }
        return bill;
    }

    /**
     * 疑似重复：同一用户下、记账日期相差 ≤ 3 天、金额相同、渠道与分类均相同的未删除账单。
     */
    private List<Bill> findDuplicates(String openid, BillSaveRequest request, LocalDate recordDate,
                                      String channel, String category) {
        return billMapper.selectList(new LambdaQueryWrapper<Bill>()
                .eq(Bill::getOpenid, openid)
                .eq(Bill::getAmount, request.getAmount())
                .eq(Bill::getPayChannelCode, channel)
                .eq(Bill::getCategoryCode, category)
                .ge(Bill::getRecordDate, recordDate.minusDays(DUPLICATE_WINDOW_DAYS))
                .le(Bill::getRecordDate, recordDate.plusDays(DUPLICATE_WINDOW_DAYS))
                .orderByDesc(Bill::getRecordDate)
                .orderByDesc(Bill::getId)
                .last("LIMIT " + DUPLICATE_CANDIDATE_LIMIT));
    }

    private DuplicateResultDTO buildDuplicateResult(List<Bill> candidates) {
        DuplicateResultDTO result = new DuplicateResultDTO();
        List<DuplicateResultDTO.Candidate> items = new ArrayList<>();
        for (Bill bill : candidates) {
            items.add(new DuplicateResultDTO.Candidate(
                    bill.getId(),
                    DateUtils.format(bill.getRecordDate()),
                    bill.getAmount(),
                    dictService.categoryName(bill.getCategoryCode())));
        }
        result.setCandidates(items);
        return result;
    }
}
