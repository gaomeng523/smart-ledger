package com.smartledger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProfileConfigurationTest {

    // 只加载 YAML 和属性绑定，避免自动配置数据源或读取环境中的私有凭据。
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withInitializer(ctx -> {
                ctx.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                new ConfigDataApplicationContextInitializer().initialize(ctx);
            })
            .withPropertyValues("spring.config.location=classpath:/", "random.uuid=01234567-89ab-cdef-0123-456789abcdef")
            .withUserConfiguration(PropertiesConfig.class);

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({CorsProperties.class, WxProperties.class, JwtProperties.class})
    static class PropertiesConfig {
    }

    @Test
    void devAllowsLocalDebuggingOnly() {
        context.withPropertyValues("spring.profiles.active=dev").run(ctx -> {
            assertThat(ctx.getBean(WxProperties.class).isMockEnabled()).isTrue();
            assertThat(ctx.getBean(JwtProperties.class).getSecret()).hasSize(36);
            CorsConfiguration cors = new TestRegistry().apiConfig(ctx.getBean(CorsProperties.class));
            assertThat(cors.checkOrigin("http://localhost:8080")).isEqualTo("http://localhost:8080");
            assertThat(cors.checkOrigin("https://example.com")).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "dev,prod"})
    void productionDoesNotInheritDevelopmentDefaults(String profiles) {
        context.withPropertyValues("spring.profiles.active=" + profiles).run(ctx -> {
            assertThat(ctx.getBean(WxProperties.class).isMockEnabled()).isFalse();
            assertThat(ctx.getBean(JwtProperties.class).getSecret()).isEmpty();
            assertThat(new TestRegistry().apiConfig(ctx.getBean(CorsProperties.class))).isNull();
        });
    }

    @Test
    void configuredProductionOriginAllowsCredentials() {
        context.withPropertyValues("spring.profiles.active=prod",
                "smartledger.cors.allowed-origin-patterns=https://app.example.com").run(ctx -> {
            CorsConfiguration cors = new TestRegistry().apiConfig(ctx.getBean(CorsProperties.class));
            assertThat(cors.checkOrigin("https://app.example.com")).isEqualTo("https://app.example.com");
            assertThat(cors.checkOrigin("https://other.example.com")).isNull();
            assertThat(cors.getAllowCredentials()).isTrue();
        });
    }

    @Test
    void wildcardDisablesCredentials() {
        CorsProperties properties = new CorsProperties();
        properties.setAllowedOriginPatterns(List.of("*"));
        assertThat(new TestRegistry().apiConfig(properties).getAllowCredentials()).isFalse();
    }

    private static class TestRegistry extends CorsRegistry {
        CorsConfiguration apiConfig(CorsProperties properties) {
            new WebMvcConfig(null, properties).addCorsMappings(this);
            return getCorsConfigurations().get("/api/**");
        }
    }
}
