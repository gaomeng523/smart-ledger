package com.smartledger.ai.parse;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.ParseResultDTO;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

/** 用户隔离的短期草稿缓存。版本标记防止提交前发出的慢请求回填旧别名。 */
@Component
public class ParseResultCache {

    record Key(String openid, LocalDate date, String text, Object version) {
    }

    private final Clock clock;
    private final Cache<Key, ParseResultDTO> results;
    private final Cache<String, Object> versions = Caffeine.newBuilder().maximumSize(1000).build();

    public ParseResultCache(AiProperties properties, Clock clock) {
        this.clock = clock;
        this.results = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(Math.max(1, properties.getCacheSeconds())))
                .maximumSize(1000).build();
    }

    Key key(String openid, String text) {
        return new Key(openid, LocalDate.now(clock), text, versions.get(openid, user -> new Object()));
    }

    ParseResultDTO get(Key key) {
        return results.getIfPresent(key);
    }

    void put(Key key, ParseResultDTO result) {
        if (versions.getIfPresent(key.openid()) == key.version()) {
            results.put(key, result);
        }
    }

    public void invalidateAfterCommit(String openid) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            invalidate(openid);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                invalidate(openid);
            }
        });
    }

    private void invalidate(String openid) {
        versions.invalidate(openid);
        results.asMap().keySet().removeIf(key -> key.openid().equals(openid));
    }
}
