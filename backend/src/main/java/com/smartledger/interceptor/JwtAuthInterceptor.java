package com.smartledger.interceptor;

import com.smartledger.common.constant.CommonConstants;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.UserContext;
import com.smartledger.mapper.UserMapper;
import com.smartledger.service.JwtTokenProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * JWT 鉴权拦截器：校验 Authorization 头，并将 openid 写入 {@link UserContext}。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthInterceptor implements HandlerInterceptor {

    private final JwtTokenProvider jwtTokenProvider;
    private final UserMapper userMapper;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 1. 拦截失败时不会执行本拦截器的 afterCompletion，先清理线程残留
        UserContext.clear();
        String header = request.getHeader(CommonConstants.AUTH_HEADER);
        if (!StringUtils.hasText(header) || !header.startsWith(CommonConstants.BEARER_PREFIX)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        String token = header.substring(CommonConstants.BEARER_PREFIX.length()).trim();
        // 2. 仅令牌解析失败返回 401，避免把状态查询异常误判为登录过期
        String openid;
        try {
            openid = jwtTokenProvider.parseOpenid(token);
        } catch (Exception e) {
            log.warn("JWT 校验失败: {}", e.getClass().getSimpleName());
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (!StringUtils.hasText(openid)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }

        // 3. 停用账号返回 403，避免小程序自动重登
        Integer status = userMapper.selectStatusByOpenid(openid);
        if (status == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        if (status == 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号已停用");
        }
        UserContext.setOpenid(openid);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        UserContext.clear();
    }
}