package com.smartledger.ai.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.ai.ask.AskService;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.AskAnswerDTO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AskEvalRunnerTest {

    private final AskService service = mock(AskService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AskEvalRunner runner = new AskEvalRunner(service, jdbc, new ObjectMapper(),
            new EvalEnvironmentGuard(new MockEnvironment()), new AiProperties());

    @Test
    void separatesCompletedRequestsFromNumericHits(@TempDir Path dir) throws Exception {
        configure(dir, """
                {"question":"总额","expect":30}
                {"question":"笔数","expect":2}
                {"question":"均价","expect":15}
                """);
        AskAnswerDTO total = new AskAnswerDTO();
        total.setRows(List.of(Map.of("total", 30)));
        total.setAnswer("支出30元");
        AskAnswerDTO count = new AskAnswerDTO();
        count.setRows(List.of(Map.of("bill_count", 2)));
        count.setAnswer("共3笔");
        when(service.answer("eval_test", "总额")).thenReturn(total);
        when(service.answer("eval_test", "笔数")).thenReturn(count);
        when(service.answer("eval_test", "均价")).thenThrow(new IllegalStateException("超时"));

        var report = runner.evaluate();
        assertThat(report).containsEntry("completed", 2).containsEntry("executionHits", 2)
                .containsEntry("answerHits", 1).containsEntry("answerAccuracy", 33.33)
                .doesNotContainKey("details");
        assertThat((List<?>) report.get("failures")).hasSize(2);
        ReflectionTestUtils.setField(runner, "includeDetails", true);
        assertThat((List<?>) runner.evaluate().get("details")).hasSize(3);
        verifyNoInteractions(jdbc);
    }

    @Test
    void emptyDatasetNeverReplacesSeedBills(@TempDir Path dir) throws Exception {
        configure(dir, "");
        ReflectionTestUtils.setField(runner, "seedEnabled", true);
        assertThatThrownBy(runner::evaluate).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("评测集为空");
        verifyNoInteractions(service, jdbc);
    }

    private void configure(Path dir, String samples) throws Exception {
        Path file = Files.writeString(dir.resolve("questions.jsonl"), samples);
        ReflectionTestUtils.setField(runner, "openid", "eval_test");
        ReflectionTestUtils.setField(runner, "datasetPath", file.toString());
        ReflectionTestUtils.setField(runner, "seedEnabled", false);
    }
}
