package com.smartledger.ai.parse;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.AiProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/** 文本和图片共用解析额度，问答保留单独额度。 */
@Component
@RequiredArgsConstructor
public class UserRateLimiter {

    public enum Scene { PARSE, ASK }

    private record Key(Scene scene, String openid) {
    }

    private final AiProperties properties;
    private final Cache<Key, AtomicInteger> counters = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(20000).build();

    public void check(Scene scene, String openid) {
        int limit = properties.getRateLimitPerMinute();
        if (limit > 0 && counters.get(new Key(scene, openid), key -> new AtomicInteger()).incrementAndGet() > limit) {
            throw new BizException(ErrorCode.PARSE_TOO_FREQUENT);
        }
    }
}
