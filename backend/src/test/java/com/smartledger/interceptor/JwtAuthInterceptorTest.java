package com.smartledger.interceptor;

import com.smartledger.common.exception.BizException;
import com.smartledger.common.exception.GlobalExceptionHandler;
import com.smartledger.common.util.UserContext;
import com.smartledger.mapper.UserMapper;
import com.smartledger.service.JwtTokenProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class JwtAuthInterceptorTest {

    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);
    private final UserMapper userMapper = mock(UserMapper.class);
    private final JwtAuthInterceptor interceptor = new JwtAuthInterceptor(tokens, userMapper);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @BeforeEach
    void setUp() {
        request.addHeader("Authorization", "Bearer token");
        when(tokens.parseOpenid("token")).thenReturn("user");
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void returnsForbiddenAndClearsStaleContextForDisabledAccount() {
        UserContext.setOpenid("previous");
        when(userMapper.selectStatusByOpenid("user")).thenReturn(0);
        BizException error = assertThrows(BizException.class, () -> interceptor.preHandle(request, response, this));
        assertThat(error.getCode()).isEqualTo(403);
        assertThat(new GlobalExceptionHandler().handleBizException(error).getStatusCode().value()).isEqualTo(403);
        assertThat(UserContext.getOpenid()).isNull();
    }

    @Test
    void clearsActiveAccountAfterCompletionEvenOnFailure() {
        when(userMapper.selectStatusByOpenid("user")).thenReturn(1);
        assertThat(interceptor.preHandle(request, response, this)).isTrue();
        assertThat(UserContext.getOpenid()).isEqualTo("user");
        interceptor.afterCompletion(request, response, this, new IllegalStateException());
        assertThat(UserContext.getOpenid()).isNull();
    }

    @Test
    void doesNotTreatStatusQueryFailureAsInvalidToken() {
        when(userMapper.selectStatusByOpenid("user")).thenThrow(new IllegalStateException("查询异常"));
        assertThrows(IllegalStateException.class, () -> interceptor.preHandle(request, response, this));
        assertThat(UserContext.getOpenid()).isNull();
    }

    @Test
    void invalidTokenDoesNotQueryUser() {
        when(tokens.parseOpenid("token")).thenThrow(new IllegalArgumentException());
        BizException error = assertThrows(BizException.class, () -> interceptor.preHandle(request, response, this));
        assertThat(error.getCode()).isEqualTo(401);
        verifyNoInteractions(userMapper);
        assertThat(UserContext.getOpenid()).isNull();
    }
}
