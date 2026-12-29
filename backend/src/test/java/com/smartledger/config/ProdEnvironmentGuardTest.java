package com.smartledger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class ProdEnvironmentGuardTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class, ProdEnvironmentGuard.class)
            .withPropertyValues("spring.profiles.active=dev,prod",
                    "smartledger.jwt.secret=0123456789abcdef0123456789abcdef",
                    "smartledger.wx.app-id=test-app",
                    "smartledger.wx.app-secret=test-secret");

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({JwtProperties.class, WxProperties.class})
    static class PropertiesConfig {
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "smartledger.jwt.secret=",
            "smartledger.jwt.secret=smart-ledger-dev-secret-key-please-change-in-production-0123456789",
            "smartledger.wx.mock-enabled=true",
            "smartledger.wx.app-id=",
            "smartledger.wx.app-secret="
    })
    void rejectsUnsafeProductionConfiguration(String override) {
        context.withPropertyValues(override).run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).hasRootCauseInstanceOf(IllegalStateException.class)
                    .hasStackTraceContaining(override.split("=")[0]);
        });
    }

    @Test
    void allowsConfiguredProductionEnvironment() {
        context.run(ctx -> assertThat(ctx).hasSingleBean(ProdEnvironmentGuard.class));
    }

    @Test
    void skipsGuardOutsideProduction() {
        context.withPropertyValues("spring.profiles.active=dev", "smartledger.wx.mock-enabled=true")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(ProdEnvironmentGuard.class));
    }
}
