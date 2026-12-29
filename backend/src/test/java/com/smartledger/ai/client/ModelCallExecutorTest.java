package com.smartledger.ai.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.AiProperties;
import com.smartledger.config.VisionProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class ModelCallExecutorTest {

    private static final String ENDPOINT = "https://model.invalid/chat/completions";
    private static final String PRIVATE = "Authorization: Bearer private-key https://example.invalid?secret=usertext";
    private final ModelCallExecutor calls = new ModelCallExecutor();
    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://model.invalid");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

    private DeepSeekClient deepSeek() {
        AiProperties config = new AiProperties();
        config.setApiKey("private-key");
        config.setMaxRetries(99);
        return new DeepSeekClient(builder.build(), config, new ObjectMapper(), calls);
    }

    @AfterEach
    void close() {
        calls.close();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429})
    void rejectedRequestsNeverRetryOrLeakBody(int status, CapturedOutput output) {
        server.expect(requestTo(ENDPOINT)).andRespond(withStatus(HttpStatus.valueOf(status)).body(PRIVATE));
        var client = deepSeek();
        assertThatThrownBy(() -> client.chat("prompt", "usertext")).isInstanceOf(BizException.class)
                .hasMessageNotContaining("private-key").hasMessageNotContaining("usertext");
        server.verify();
        assertThat(output.getAll()).contains("status=" + status)
                .doesNotContain("private-key", "Authorization", "usertext", "?secret=", "retries=1");
    }

    @Test
    void retryCountIsBoundedEvenIfConfigurationIsExcessive() {
        var count = new AtomicInteger();
        assertThatThrownBy(() -> calls.execute(ModelCallExecutor.Platform.VISION, 2000, 99, () -> {
            count.incrementAndGet();
            throw new SocketTimeoutException(PRIVATE);
        })).isInstanceOf(BizException.class);
        assertThat(count).hasValue(2);
    }

    @Test
    void retriesServerErrorsOnce() {
        server.expect(requestTo(ENDPOINT)).andRespond(withServerError());
        server.expect(requestTo(ENDPOINT)).andRespond(withSuccess(
                "{\"choices\":[{\"message\":{\"content\":\"{}\"}}]}", MediaType.APPLICATION_JSON));
        assertThat(deepSeek().chat("prompt", "text").getRaw()).isNotNull();
        server.verify();
    }

    @Test
    void malformedOutputAndEmbeddedErrorsStayPrivate(CapturedOutput output) {
        server.expect(requestTo(ENDPOINT)).andRespond(withSuccess(
                "{\"choices\":[{\"message\":{\"content\":\"usertext\"}}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(ENDPOINT)).andRespond(withSuccess(
                "{\"error\":{\"message\":\"private-key\"}}", MediaType.APPLICATION_JSON));
        var client = deepSeek();
        assertThatThrownBy(() -> client.chat("prompt", "usertext")).isInstanceOf(BizException.class);
        VisionProperties vision = new VisionProperties();
        vision.setApiKey("private-key");
        var image = new VisionClient(builder.build(), vision, new ObjectMapper(), calls);
        assertThatThrownBy(() -> image.chat("prompt", new byte[]{1}, "image/png"))
                .isInstanceOf(BizException.class).hasMessageNotContaining("private-key");
        server.verify();
        assertThat(output.getAll()).doesNotContain("private-key", "usertext");
    }

    @Test
    void retryCannotRestartTotalBudget(CapturedOutput output) {
        var count = new AtomicInteger();
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            assertThatThrownBy(() -> calls.execute(ModelCallExecutor.Platform.DEEPSEEK, 250, 10, () -> {
                if (count.incrementAndGet() == 1) {
                    throw new ResourceAccessException(PRIVATE, new SocketTimeoutException(PRIVATE));
                }
                Thread.sleep(5000);
                return "late";
            })).isInstanceOf(BizException.class);
        });
        assertThat(count).hasValue(2);
        assertThat(output.getAll()).contains("TimeoutException").doesNotContain("private-key", "usertext");
    }

    @Test
    void polishHonorsSmallRemainingBudget() {
        server.expect(requestTo(ENDPOINT)).andRespond(request -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return withServerError().createResponse(request);
        });
        var client = deepSeek();
        assertTimeoutPreemptively(Duration.ofSeconds(1), () ->
                assertThatThrownBy(() -> client.polish("prompt", "text", 256, 100))
                        .isInstanceOf(BizException.class));
    }
}
