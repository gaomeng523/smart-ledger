package com.smartledger.config;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 生产环境启动守卫，拒绝模拟登录、历史开发密钥和缺失的微信凭据。
 */
@Component
@Profile("prod")
@Lazy(false)
@RequiredArgsConstructor
public class ProdEnvironmentGuard {

    private static final String LEGACY_DEV_SECRET =
            "smart-ledger-dev-secret-key-please-change-in-production-0123456789";

    private final WxProperties wxProperties;
    private final JwtProperties jwtProperties;

    @PostConstruct
    void validate() {
        if (wxProperties.isMockEnabled()) {
            throw new IllegalStateException("生产环境禁止开启 smartledger.wx.mock-enabled");
        }
        String secret = jwtProperties.getSecret();
        if (!StringUtils.hasText(secret) || LEGACY_DEV_SECRET.equals(secret.strip())) {
            throw new IllegalStateException("生产环境必须配置独立的 smartledger.jwt.secret");
        }
        if (!StringUtils.hasText(wxProperties.getAppId()) || !StringUtils.hasText(wxProperties.getAppSecret())) {
            throw new IllegalStateException("生产环境必须配置 smartledger.wx.app-id 和 smartledger.wx.app-secret");
        }
    }
}
