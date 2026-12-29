package com.smartledger.service;

import com.smartledger.entity.AiParseLog;
import com.smartledger.mapper.AiParseLogMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AiParseLogServiceTest {

    @Test
    void boundsAndScrubsPersistedFields() {
        AiParseLogMapper mapper = mock(AiParseLogMapper.class);
        var service = new AiParseLogService(mapper);
        String huge = "账".repeat(5000);
        service.record("u", huge, huge, "model", true, null, null, 1, 1, 1);
        service.record("u", "Authorization: Bearer sensitive", "{\"api_key\":\"sensitive\"}",
                "model", false, "400", "https://host/?password=sensitive", 1, null, null);

        var rows = ArgumentCaptor.forClass(AiParseLog.class);
        verify(mapper, times(2)).insert(rows.capture());
        assertThat(rows.getAllValues().get(0).getInputText()).hasSize(500);
        assertThat(rows.getAllValues().get(0).getOutputJson()).hasSize(4096);
        assertThat(rows.getValue().getErrorMsg()).doesNotContain("sensitive");
        assertThat(rows.getValue().getInputText()).doesNotContain("sensitive");
        assertThat(rows.getValue().getOutputJson()).doesNotContain("sensitive");
    }
}
