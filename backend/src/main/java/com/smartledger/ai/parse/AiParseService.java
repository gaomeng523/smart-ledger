package com.smartledger.ai.parse;

import com.smartledger.ai.client.DeepSeekClient;
import com.smartledger.ai.client.VisionClient;
import com.smartledger.ai.dto.DeepSeekResult;
import com.smartledger.ai.rag.RagExample;
import com.smartledger.ai.rag.RagService;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.DateUtils;
import com.smartledger.config.AiProperties;
import com.smartledger.config.VisionProperties;
import com.smartledger.dto.response.AliasResolveDTO;
import com.smartledger.dto.response.ParseResultDTO;
import com.smartledger.service.AiParseLogService;
import com.smartledger.service.AliasService;
import com.smartledger.service.ImageStorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * AI 解析编排（核心）：构建 Prompt → 调用模型 → 校验归一 → 记录日志 → 返回结果。
 *
 * <p>本服务只产出「待确认草稿」，不写账单表；落库由 BillService.save 负责。</p>
 */
@RequiredArgsConstructor
@Service
public class AiParseService {

    private final AiProperties aiProperties;
    private final VisionProperties visionProperties;
    private final PromptBuilder promptBuilder;
    private final DeepSeekClient deepSeekClient;
    private final VisionClient visionClient;
    private final ParseResultValidator validator;
    private final AiParseLogService aiParseLogService;
    private final AliasService aliasService;
    private final LocalRuleBillParser rules;
    private final ImageStorageService imageStorageService;
    private final RagService ragService;
    private final ParseResultCache resultCache;
    private final UserRateLimiter rateLimiter;

    /**
     * 解析自然语言文本，返回待确认草稿。
     */
    public ParseResultDTO parse(String openid, String text) {
        String input = text == null ? "" : text.trim();
        if (!StringUtils.hasText(input)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "输入文本不能为空");
        }
        if (input.length() > aiProperties.getMaxInputLength()) {
            throw new BizException(ErrorCode.PARAM_ERROR,
                    "输入文本长度不能超过 " + aiProperties.getMaxInputLength() + " 字符");
        }

        rateLimiter.check(UserRateLimiter.Scene.PARSE, openid);

        // V2 别名词典：解析前先做别名匹配；命中分类且能提取金额时直接返回，跳过 AI（省成本）
        ParseResultCache.Key cacheKey = resultCache.key(openid, input);
        AliasResolveDTO alias = aliasService.resolve(openid, input);
        if (alias.getCategoryCode() != null) {
            BigDecimal aliasAmount = rules.extractAmount(input);
            if (aliasAmount.compareTo(BigDecimal.ZERO) > 0) {
                return rules.buildFromAlias(input, alias, aliasAmount);
            }
        }

        ParseResultDTO cached = resultCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }

        // 未启用大模型时走本地规则解析：金额 / 日期 / 渠道 / 分类关键词，零网络调用
        if (!aiProperties.isEnabled()) {
            return rules.parse(input, alias);
        }

        long start = System.currentTimeMillis();
        DeepSeekResult result;
        try {
            // RAG：按语义召回相似历史记账，作为 few-shot 注入；未开启时返回空列表，Prompt 与原来一致
            List<RagExample> examples = ragService.retrieve(input);
            result = deepSeekClient.chat(promptBuilder.buildSystemPrompt(examples), input);
        } catch (BizException e) {
            long cost = System.currentTimeMillis() - start;
            aiParseLogService.record(openid, input, null, aiProperties.getModel(), false,
                    String.valueOf(e.getCode()), e.getMessage(), cost, null, null);
            throw new BizException(e.getCode(), e.getMessage(), rules.buildFallback(input));
        }

        long cost = System.currentTimeMillis() - start;
        ParseResultDTO dto = validator.normalize(result.getRaw());
        rules.applyAlias(dto, alias);
        aiParseLogService.record(openid, input, result.getContent(), aiProperties.getModel(), true,
                null, null, cost, result.getPromptTokens(), result.getCompletionTokens());

        if (dto.getAmount() == null || dto.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(ErrorCode.AMOUNT_UNRECOGNIZED, ErrorCode.AMOUNT_UNRECOGNIZED.getMessage(), dto);
        }

        resultCache.put(cacheKey, dto);
        return dto;
    }

    /**
     * 仅用本地规则解析，供离线评测做对照组（不调用模型、不写日志、不限流）。
     */
    public ParseResultDTO parseRulesOnly(String text) {
        return rules.parse(text, new AliasResolveDTO());
    }

    /**
     * 拍照识别：保存图片 → 视觉模型识别 → 校验归一，返回待确认草稿。
     *
     * <p>图片地址随草稿返回，前端保存账单时一并带上。</p>
     */
    public ParseResultDTO parseImage(String openid, MultipartFile file) {
        rateLimiter.check(UserRateLimiter.Scene.PARSE, openid);

        ImageStorageService.StoredImage image = imageStorageService.store(openid, file);
        String inputLog = "[图片]" + image.url();

        if (!visionProperties.isEnabled() || !StringUtils.hasText(visionProperties.getApiKey())) {
            throw new BizException(ErrorCode.AI_PARSE_FAILED, "小票已保存，请补充金额与分类",
                    buildImageFallback(image.url()));
        }

        long start = System.currentTimeMillis();
        DeepSeekResult result;
        try {
            result = visionClient.chat(promptBuilder.buildReceiptPrompt(), image.bytes(), image.mimeType());
        } catch (BizException e) {
            aiParseLogService.record(openid, inputLog, null, visionProperties.getModel(), false,
                    String.valueOf(e.getCode()), e.getMessage(),
                    System.currentTimeMillis() - start, null, null);
            throw new BizException(e.getCode(), e.getMessage(), buildImageFallback(image.url()));
        }

        long cost = System.currentTimeMillis() - start;
        ParseResultDTO dto = validator.normalize(result.getRaw());
        dto.setImageUrl(image.url());
        aiParseLogService.record(openid, inputLog, result.getContent(), visionProperties.getModel(), true,
                null, null, cost, result.getPromptTokens(), result.getCompletionTokens());

        if (dto.getAmount() == null || dto.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException(ErrorCode.AMOUNT_UNRECOGNIZED, ErrorCode.AMOUNT_UNRECOGNIZED.getMessage(), dto);
        }
        return dto;
    }

    /**
     * 图片识别不可用时的兜底草稿：图片已保存，字段全部交给用户补全。
     */
    private ParseResultDTO buildImageFallback(String imageUrl) {
        ParseResultDTO dto = new ParseResultDTO();
        dto.setBillType(0);
        dto.setAmount(BigDecimal.ZERO);
        dto.setRecordDate(DateUtils.format(LocalDate.now()));
        dto.setConfidence(BigDecimal.ZERO);
        dto.setNeedConfirm(true);
        dto.setImageUrl(imageUrl);
        dto.getMissingFields().add("amount");
        dto.getMissingFields().add("payChannelCode");
        dto.getMissingFields().add("categoryCode");
        return dto;
    }
}
