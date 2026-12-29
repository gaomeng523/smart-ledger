package com.smartledger.config;

import com.smartledger.interceptor.JwtAuthInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Web MVC 配置：拦截器注册、CORS 与静态资源映射。
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final JwtAuthInterceptor jwtAuthInterceptor;
    private final CorsProperties corsProperties;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(jwtAuthInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/wx/login",
                        "/api/health"
                );
    }

    // 小票图片不再做 /uploads/** 静态映射：该路径不经过鉴权拦截器，任何人都能直读。
    // 现在统一走 GET /api/upload/image?path=...（需登录）。

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        List<String> patterns = corsProperties.getAllowedOriginPatterns().stream()
                .map(String::trim)
                .filter(pattern -> !pattern.isEmpty())
                .toList();
        if (patterns.isEmpty()) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOriginPatterns(patterns.toArray(String[]::new))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(!patterns.contains("*"))
                .maxAge(3600);
    }
}