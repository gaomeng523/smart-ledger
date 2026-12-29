package com.smartledger.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * API 跨域来源白名单，空列表表示不开放跨域。
 */
@Data
@ConfigurationProperties(prefix = "smartledger.cors")
public class CorsProperties {

    private List<String> allowedOriginPatterns = List.of();
}
