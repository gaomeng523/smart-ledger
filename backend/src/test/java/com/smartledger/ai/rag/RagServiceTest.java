package com.smartledger.ai.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartledger.config.RagProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RagServiceTest {

    @TempDir
    Path directory;

    private final EmbeddingClient client = mock(EmbeddingClient.class);
    private final Clock clock = mock(Clock.class);

    private RagService service(int count) throws Exception {
        Path bank = directory.resolve("bank.jsonl");
        Files.writeString(bank, "{\"text\":\"午餐\",\"categoryCode\":\"FOOD\"}\n".repeat(count));
        RagProperties properties = new RagProperties();
        properties.setEnabled(true);
        properties.setApiKey("test");
        properties.setBankPath(bank.toString());
        return new RagService(properties, client, new ObjectMapper(), clock);
    }

    @Test
    void recoversAfterCooldownAndPublishesDefensiveCopies() throws Exception {
        RagService rag = service(1);
        double[] sample = {1, 0};
        when(client.embed(List.of("午餐"))).thenThrow(new IllegalStateException()).thenReturn(List.of(sample));
        when(client.embed(List.of("今天"))).thenReturn(List.of(new double[]{1, 0}));
        assertThat(rag.retrieve("今天")).isEmpty();
        when(clock.millis()).thenReturn(44000L);
        assertThat(rag.retrieve("今天")).isEmpty();
        verify(client).embed(List.of("午餐"));
        when(clock.millis()).thenReturn(45001L);
        assertThat(rag.retrieve("今天")).hasSize(1);
        sample[0] = -1;
        assertThat(rag.retrieve("今天")).hasSize(1);
        assertThat(rag.size()).isOne();
    }

    @Test
    void limitsExamplesAndRejectsOversizedDimensions() throws Exception {
        RagService rag = service(510);
        when(client.embed(anyList())).thenAnswer(call -> {
            List<String> texts = call.getArgument(0);
            assertThat(texts).hasSize(RagService.MAX_EXAMPLES);
            return java.util.Collections.nCopies(texts.size(), new double[4097]);
        });
        assertThat(rag.retrieve("查询")).isEmpty();
        assertThat(rag.size()).isZero();
        verify(client).embed(anyList());
    }
}
