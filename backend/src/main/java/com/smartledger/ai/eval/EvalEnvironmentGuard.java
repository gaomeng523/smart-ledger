package com.smartledger.ai.eval;

import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 离线评测共用的环境与账号检查。
 */
@Component
@RequiredArgsConstructor
class EvalEnvironmentGuard {

    private final Environment environment;

    void checkEnvironment() {
        if (environment.matchesProfiles("prod")
                && !environment.getProperty("smartledger.eval.isolated-environment-confirmed", Boolean.class, false)) {
            throw new IllegalStateException("prod 下禁止评测，除非已显式确认使用隔离的非生产评测库");
        }
    }

    void checkAccount(String openid) {
        checkEnvironment();
        if (openid == null || !(openid.startsWith("__eval_") || openid.startsWith("eval_"))) {
            throw new IllegalStateException("评测 openid 必须以 __eval_ 或 eval_ 开头");
        }
    }
}
