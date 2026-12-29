package com.smartledger.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.WxProperties;
import com.smartledger.dto.request.WxLoginRequest;
import com.smartledger.dto.response.LoginResponse;
import com.smartledger.entity.User;
import com.smartledger.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WxLoginServiceTest {

    private final UserMapper userMapper = mock(UserMapper.class);
    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);
    private final RestClient client = mock(RestClient.class);
    private final WxProperties wx = new WxProperties();
    private final MockEnvironment environment = new MockEnvironment();
    private final WxLoginService service = new WxLoginService(client, wx, userMapper, tokens,
            new ObjectMapper(), environment);
    private final WxLoginRequest request = new WxLoginRequest();

    @BeforeEach
    void setUp() {
        wx.setMockEnabled(true);
        request.setCode("test-code");
    }

    @Test
    void reloadsConcurrentWinnerAsExistingUser() {
        User winner = new User();
        winner.setStatus(1);
        when(userMapper.selectOne(any())).thenReturn(null, winner);
        when(userMapper.insert(any(User.class))).thenThrow(new DuplicateKeyException("uk_openid"));
        when(tokens.createToken(startsWith("mock_"))).thenReturn("token");

        LoginResponse response = service.login(request);

        assertThat(response.getIsNewUser()).isFalse();
        assertThat(response.getToken()).isEqualTo("token");
        verify(userMapper, times(2)).selectOne(any());
    }

    @Test
    void doesNotSwallowUnexplainedDuplicateKey() {
        DuplicateKeyException failure = new DuplicateKeyException("other");
        when(userMapper.insert(any(User.class))).thenThrow(failure);
        assertThatThrownBy(() -> service.login(request)).isSameAs(failure);
        verifyNoInteractions(tokens);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void disabledAccountCannotUpdateNicknameOrReceiveToken(boolean concurrentInsert) {
        User disabled = new User();
        disabled.setStatus(0);
        request.setNickname("新昵称");
        if (concurrentInsert) {
            when(userMapper.selectOne(any())).thenReturn(null, disabled);
            when(userMapper.insert(any(User.class))).thenThrow(new DuplicateKeyException("uk_openid"));
        } else {
            when(userMapper.selectOne(any())).thenReturn(disabled);
        }

        BizException error = assertThrows(BizException.class, () -> service.login(request));

        assertThat(error.getCode()).isEqualTo(403);
        assertThat(error.getMessage()).isEqualTo("账号已停用");
        verify(userMapper, never()).updateById(any(User.class));
        verifyNoInteractions(tokens);
    }

    @Test
    void rejectsMockLoginInProductionEvenWithoutStartupGuard() {
        environment.setActiveProfiles("prod");
        assertThat(assertThrows(BizException.class, () -> service.login(request)).getCode()).isEqualTo(403);
        verifyNoInteractions(client, userMapper, tokens);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void doesNotLogWechatRequestOnFailure(CapturedOutput output) {
        wx.setMockEnabled(false);
        wx.setAppId("test-app");
        wx.setAppSecret("test-secret");
        when(client.get()).thenThrow(new RestClientException("url?secret=test-secret&js_code=test-code"));
        assertThat(assertThrows(BizException.class, () -> service.login(request)).getCode()).isEqualTo(1001);
        assertThat(output.getAll()).doesNotContain("test-secret", "test-code");
    }
}
