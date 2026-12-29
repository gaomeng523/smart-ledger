package com.smartledger.ai.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.ask.AskService;
import com.smartledger.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class EvalEnvironmentGuardTest {

    private final MockEnvironment environment = new MockEnvironment();
    private final EvalEnvironmentGuard guard = new EvalEnvironmentGuard(environment);
    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final AskService askService = mock(AskService.class);

    @ParameterizedTest
    @ValueSource(strings = {"dev", "prod"})
    void refusesRealAccountBeforeAnySqlEvenWhenIsolationConfirmed(String profile) {
        environment.setActiveProfiles(profile);
        environment.setProperty("smartledger.eval.isolated-environment-confirmed", "true");
        assertThatThrownBy(() -> runner("real_eval_user").run(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("openid");
        verifyNoInteractions(jdbcTemplate, askService);
    }

    @Test
    void bothRunnersRefuseProductionByDefault() {
        environment.setActiveProfiles("dev", "prod");
        assertThatThrownBy(() -> runner("eval_ask_user").run(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("prod");
        EvalRunner parser = new EvalRunner(null, null, null, null, null, null, null, guard);
        assertThatThrownBy(() -> parser.run(null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("prod");
        verifyNoInteractions(jdbcTemplate, askService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"eval_ask_user", "__eval_ask_user"})
    void allowsOnlyEvaluationAccountsInConfirmedEnvironment(String openid) {
        environment.setActiveProfiles("prod");
        environment.setProperty("smartledger.eval.isolated-environment-confirmed", "true");
        assertThatCode(() -> guard.checkAccount(openid)).doesNotThrowAnyException();
    }

    private AskEvalRunner runner(String openid) {
        AskEvalRunner runner = new AskEvalRunner(askService, jdbcTemplate, new ObjectMapper(), guard, new AiProperties());
        ReflectionTestUtils.setField(runner, "openid", openid);
        ReflectionTestUtils.setField(runner, "seedEnabled", true);
        return runner;
    }
}
