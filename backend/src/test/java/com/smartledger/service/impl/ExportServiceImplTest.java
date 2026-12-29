package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.UserContext;
import com.smartledger.controller.ExportController;
import com.smartledger.entity.Bill;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.CategoryMapper;
import com.smartledger.mapper.PayChannelMapper;
import com.smartledger.service.DictService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ExportServiceImplTest {

    private final BillMapper mapper = mock(BillMapper.class);
    private final ExportServiceImpl service = new ExportServiceImpl(mapper,
            new DictService(mock(CategoryMapper.class), mock(PayChannelMapper.class)));
    private final LocalDate end = LocalDate.of(2024, 3, 1);
    private final LocalDate start = end.minusDays(1);

    @Test
    void cursorSqlKeepsOwnershipAndExclusiveOrder() {
        MybatisConfiguration config = new MybatisConfiguration();
        config.addMapper(BillMapper.class);
        var statement = config.getMappedStatement(BillMapper.class.getName() + ".selectExportBatch");
        String first = statement.getBoundSql(Map.of()).getSql();
        String next = statement.getBoundSql(Map.of("cursorDate", end, "cursorId", 7L))
                .getSql().replaceAll("\\s+", " ");
        assertThat(first).doesNotContain("id <");
        assertThat(next).contains("openid = ? AND deleted = 0", "record_date BETWEEN ? AND ?",
                "AND (record_date < ? OR (record_date = ? AND id < ?))",
                "ORDER BY record_date DESC, id DESC LIMIT ?").doesNotContain("OFFSET", "SELECT *");
    }

    @Test
    void validatesBeforeWritingHeadersOrBody() {
        var response = new MockHttpServletResponse();
        var controller = new ExportController(service);
        UserContext.setOpenid("u");
        try {
            for (String input : new String[]{"2026-02-31", "2024-03-02"}) {
                assertThatThrownBy(() -> controller.exportBill(input, end.toString(), response))
                        .isInstanceOf(BizException.class);
                assertThat(response.getHeaderNames()).isEmpty();
                assertThat(response.getContentAsByteArray()).isEmpty();
            }
            assertThat(service.resolveRange("", end.toString()).start()).isEqualTo(end.minusYears(1));
            assertThat(service.resolveRange(null, null).end()).isEqualTo(LocalDate.now());
            verifyNoInteractions(mapper);
        } finally {
            UserContext.clear();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 731, 10020})
    void streamsWithExclusiveDateAndIdCursor(int size) {
        var out = new ByteArrayOutputStream();
        var offset = new AtomicInteger();
        when(mapper.selectExportBatch(eq("u"), eq(start), eq(end), any(), any(), eq(500))).thenAnswer(call -> {
            int from = offset.get();
            LocalDate cursor = call.getArgument(3);
            Long id = call.getArgument(4);
            if (from == 0) {
                assertThat(cursor).isNull();
                assertThat(id).isNull();
            } else {
                assertThat(out.size()).isGreaterThan(500);
                assertThat(cursor).isEqualTo(row(from - 1).getRecordDate());
                assertThat(id).isEqualTo(row(from - 1).getId());
            }
            int to = Math.min(from + 500, size);
            offset.set(to);
            return IntStream.range(from, to).mapToObj(this::row).toList();
        });
        service.writeBillCsv("u", start, end, out);
        String csv = out.toString(StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFF记账日期,类型,分类,支付渠道,金额,标签,备注,原始输入,来源\r\n");
        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(Math.min(size, 10000) + 1);
        for (int i = 0; i < lines.length - 1; i++) {
            assertThat(lines[i + 1]).startsWith(row(i).getRecordDate().toString()).endsWith(",row" + i + ",文本");
        }
        assertThat(offset.get()).isEqualTo(Math.min(size, 10000));
    }

    @Test
    void protectsFormulasAfterWhitespaceAndQuotesCsv() {
        var out = new ByteArrayOutputStream();
        var fields = java.util.List.of("  =1", "+2", " -3", " @x", "\ttext", " \rtest", "a,\"b");
        when(mapper.selectExportBatch("u", start, end, null, null, 500)).thenReturn(fields.stream().map(text -> {
            Bill bill = row(0);
            bill.setRemark(text);
            return bill;
        }).toList());
        service.writeBillCsv("u", start, end, out);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("'  =1", "'+2", "' -3", "' @x",
                "'\ttext", "\"' \rtest\"", "\"a,\"\"b\"");
    }

    private Bill row(int index) {
        Bill bill = new Bill();
        bill.setRecordDate(index < 521 ? end : start);
        bill.setId(index < 521 ? 521L - index : 30000L - index);
        bill.setAmount(BigDecimal.ONE);
        bill.setCategoryCode("FOOD");
        bill.setRecordText("row" + index);
        bill.setSource(1);
        return bill;
    }
}
