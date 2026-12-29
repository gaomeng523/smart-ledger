package com.smartledger.service;

import com.smartledger.entity.AiParseLog;
import com.smartledger.mapper.AiParseLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.regex.Pattern;

/**
 * AI 解析日志服务。记录失败不影响主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiParseLogService {

    private static final int MAX_INPUT_LEN = 500;

    private static final int MAX_OUTPUT_LEN = 4096;
    /** 检测到凭据时整段隐藏，避免嵌套 JSON、带空格的令牌或截断后的尾部泄露。 */
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)authorization|bearer\\s+|api[-_ ]?key|sk-[a-z0-9]|password|passwd|secret|token|"
                    + "session[-_]?key|js_code|cookie|密钥|密码|验证码|https?://[^\\s?]*\\?");

    private final AiParseLogMapper aiParseLogMapper;

    public void record(String openid,
                       String inputText,
                       String outputJson,
                       String model,
                       boolean success,
                       String errorCode,
                       String errorMsg,
                       long costMs,
                       Integer promptTokens,
                       Integer completionTokens) {
        try {
            AiParseLog entity = new AiParseLog();
            entity.setOpenid(openid);
            entity.setInputText(sanitize(inputText, MAX_INPUT_LEN));
            entity.setOutputJson(sanitize(outputJson, MAX_OUTPUT_LEN));
            entity.setModel(model);
            entity.setSuccess(success ? 1 : 0);
            entity.setErrorCode(errorCode);
            entity.setErrorMsg(sanitize(errorMsg, 255));
            entity.setCostMs((int) costMs);
            entity.setPromptTokens(promptTokens);
            entity.setCompletionTokens(completionTokens);
            aiParseLogMapper.insert(entity);
        } catch (Exception e) {
            log.warn("写入 AI 解析日志失败: {}", e.getClass().getSimpleName());
        }
    }

    private String sanitize(String text, int max) {
        if (text == null) {
            return null;
        }
        int end = Math.min(text.length(), max);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        String bounded = text.substring(0, end);
        return SENSITIVE.matcher(bounded).find() ? "[已脱敏]" : bounded;
    }
}