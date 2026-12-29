package com.smartledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.WxProperties;
import com.smartledger.dto.request.WxLoginRequest;
import com.smartledger.dto.response.LoginResponse;
import com.smartledger.entity.User;
import com.smartledger.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 微信登录服务：code2Session → 查询/创建用户 → 签发 JWT。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WxLoginService {

    private final RestClient wxRestClient;
    private final WxProperties wxProperties;
    private final UserMapper userMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    public LoginResponse login(WxLoginRequest request) {
        // 1. 解析微信身份，生产环境即使绕过启动校验也禁止模拟登录
        String openid = resolveOpenid(request.getCode());
        User user = findUser(openid);

        // 2. 首次登录由 uk_openid 仲裁，并发插入失败后回读已提交的用户
        boolean isNewUser = false;
        if (user == null) {
            user = new User();
            user.setOpenid(openid);
            user.setNickname(request.getNickname());
            user.setStatus(1);
            try {
                userMapper.insert(user);
                isNewUser = true;
            } catch (DuplicateKeyException e) {
                user = findUser(openid);
                if (user == null) {
                    throw e;
                }
            }
        }

        // 3. 先检查账号状态，再更新昵称，避免覆盖并发停用操作
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "账号已停用");
        }
        if (StringUtils.hasText(request.getNickname()) && !request.getNickname().equals(user.getNickname())) {
            User patch = new User();
            patch.setId(user.getId());
            patch.setNickname(request.getNickname());
            userMapper.updateById(patch);
        }

        // 4. 仅为通过状态校验的用户签发 JWT
        LoginResponse response = new LoginResponse();
        response.setToken(jwtTokenProvider.createToken(openid));
        response.setIsNewUser(isNewUser);
        response.setExpiresIn(jwtTokenProvider.getExpireSeconds());
        return response;
    }

    private User findUser(String openid) {
        return userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getOpenid, openid));
    }

    private String resolveOpenid(String code) {
        if (wxProperties.isMockEnabled()) {
            if (environment.matchesProfiles("prod")) {
                throw new BizException(ErrorCode.FORBIDDEN, "生产环境禁止模拟登录");
            }
            // 本地开发：无真实小程序凭据时，用 code 派生稳定的 mock openid
            return "mock_" + md5(code).substring(0, 20);
        }
        if (!StringUtils.hasText(wxProperties.getAppId()) || !StringUtils.hasText(wxProperties.getAppSecret())) {
            throw new BizException(ErrorCode.WX_LOGIN_FAILED, "未配置微信 AppId / AppSecret");
        }
        try {
            String responseJson = wxRestClient.get()
                    .uri(uriBuilder -> uriBuilder.path("/sns/jscode2session")
                            .queryParam("appid", wxProperties.getAppId())
                            .queryParam("secret", wxProperties.getAppSecret())
                            .queryParam("js_code", code)
                            .queryParam("grant_type", "authorization_code")
                            .build())
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(responseJson);
            int errcode = root.path("errcode").asInt(0);
            String openid = root.path("openid").asText(null);
            if (errcode != 0 || !StringUtils.hasText(openid)) {
                log.warn("code2Session 失败: errcode={}", errcode);
                throw new BizException(ErrorCode.WX_LOGIN_FAILED);
            }
            return openid;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // 异常消息和堆栈可能包含携带凭据的请求 URL
            log.error("调用微信 code2Session 异常: {}", e.getClass().getSimpleName());
            throw new BizException(ErrorCode.WX_LOGIN_FAILED);
        }
    }

    private String md5(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (Exception e) {
            return Integer.toHexString(text == null ? 0 : text.hashCode());
        }
    }
}