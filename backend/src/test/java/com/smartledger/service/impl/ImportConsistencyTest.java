package com.smartledger.service.impl;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.entity.Bill;
import com.smartledger.entity.ImportRecord;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.ImportRecordMapper;
import com.smartledger.service.DictService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class ImportConsistencyTest {

    private static final String HEADER = "交易时间,交易类型,商品,收/支,金额(元)\r\n";
    private static final String ROW = "2026-01-02,商户消费,商品,支出,10.01\r\n";
    private final BillMapper bills = mock(BillMapper.class);
    private final ImportRecordMapper records = mock(ImportRecordMapper.class);
    private final Connection connection = mock(Connection.class);
    private ImportServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(connection);
        service = new ImportServiceImpl(records, bills, mock(DictService.class),
                new TransactionTemplate(new DataSourceTransactionManager(source)));
    }

    @Test
    void wechatUsesDirectionInsteadOfTransactionTypeAndPreservesQuotedPhysicalLines() {
        String text = "\uFEFF微信支付账单明细\r\n" + HEADER
                + "2026-01-02 11:20:11,支出,\"双引号\"\"商品,描述\r\n第二行\",收入,\"¥1,234.50\"\r\n"
                + "2026-01-01,收入,其他,不计收支,10\r\n"
                + "2026-01-01,收入,其他,/,10\r\n"
                + "2026-01-01,收入,其他,未知,10\r\n";
        var parsed = CsvBillParser.parse(text.getBytes(StandardCharsets.UTF_8), "WECHAT");
        assertThat(parsed.entries()).hasSize(1);
        var row = parsed.entries().get(0);
        assertThat(row.billType()).isEqualTo(1);
        assertThat(row.line()).isEqualTo(3);
        assertThat(row.remark()).isEqualTo("双引号\"商品,描述\r\n第二行");
        assertThat(row.amount()).isEqualByComparingTo("1234.50");
        assertThat(parsed.failures()).hasSize(3);
        assertThat(parsed.failures().get(0).getLine()).isEqualTo(5);
        assertThat(parsed.failures().get(2).getReason()).contains("方向");
    }

    @Test
    void alipayGbkRespectsAmountPrecisionAndPreviewWritesNothing() {
        String text = "交易创建时间,商品名称,收/支,金额（元）\n"
                + "2026/1/2,\"商品,\"\"描述\"\"\n第二行\",支出,0.01\n"
                + "2026/1/2,其他,收入,99999999.99\n"
                + "2026/1/2,其他,收入,1.234\n"
                + "2026/1/2,其他,不计收支,1\n";
        byte[] bytes = text.getBytes(Charset.forName("GBK"));
        var parsed = CsvBillParser.parse(bytes, "ALIPAY");
        assertThat(parsed.entries().get(0).remark()).isEqualTo("商品,\"描述\"\n第二行");
        assertThat(parsed.entries().get(0).billType()).isZero();
        var result = service.importBills("u", file(bytes), "alipay", true);
        assertThat(result.getTotalCount()).isEqualTo(4);
        assertThat(result.getSuccessCount()).isEqualTo(2);
        assertThat(result.getFailCount()).isEqualTo(2);
        assertThat(result.getImportId()).isNull();
        verifyNoInteractions(bills, records, connection);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.001", "100000000", "1e3", "+-1.23"})
    void invalidAmountsCannotBecomePositiveBills(String value) {
        var parsed = CsvBillParser.parse((HEADER + ROW.replace("10.01", value)).getBytes(StandardCharsets.UTF_8), "WECHAT");
        assertThat(parsed.entries()).isEmpty();
        assertThat(parsed.failures().get(0).getReason()).contains("金额");
    }

    @ParameterizedTest
    @ValueSource(strings = {"交易时间,交易类型,金额\n2026-01-02,收入,10", "交易时间,收/支,金额\n2026-01-02,支出,\"10"})
    void missingDirectionOrUnclosedQuotesFailBeforeRegistration(String text) {
        BizException error = assertThrows(BizException.class,
                () -> service.importBills("u", file(text.getBytes(StandardCharsets.UTF_8)), "WECHAT", false));
        assertThat(error.getCode()).isEqualTo(ErrorCode.IMPORT_FORMAT_ERROR.getCode());
        verifyNoInteractions(records, bills);
    }

    @Test
    void activeFileHashPreventsRepeatRegistration() throws Exception {
        byte[] bytes = (HEADER + ROW).getBytes(StandardCharsets.UTF_8);
        String hash = hash(bytes);
        when(records.lockOwner("u")).thenReturn(1L);
        when(records.findActive("u", "WECHAT", hash)).thenReturn(9L);
        assertThatThrownBy(() -> service.importBills("u", file(bytes), "wechat", false))
                .isInstanceOf(BizException.class).hasMessage("该账单文件已导入，如需重导请先撤销原批次");
        var order = inOrder(records);
        order.verify(records).lockOwner("u");
        order.verify(records).findActive("u", "WECHAT", hash);
        verify(records, never()).insert(any(ImportRecord.class));
        verifyNoInteractions(bills);
    }

    @Test
    void persistsOriginalHashAndBatchIdentityWithPartialFailure() throws Exception {
        register();
        byte[] bytes = (HEADER + ROW + ROW.replace("支出", "/")).getBytes(StandardCharsets.UTF_8);
        when(bills.insert(any(Bill.class))).thenReturn(1);
        when(records.progress(9L, "u", 1, 2)).thenReturn(1);
        var result = service.importBills("u", file(bytes), "wechat", false);
        assertThat(result.getImportId()).isEqualTo(9L);
        ArgumentCaptor<ImportRecord> batch = ArgumentCaptor.forClass(ImportRecord.class);
        verify(records).insert(batch.capture());
        assertThat(batch.getValue().getFileSha256()).isEqualTo(hash(bytes));
        assertThat(batch.getValue().getFailCount()).isEqualTo(1);
        verify(bills).insert(argThat((Bill b) -> b.getImportId() == 9L && b.getRequestId().equals("imp-9-2")));
        verify(records).progress(9L, "u", 1, 2);
        verify(connection, times(2)).commit();
    }

    @Test
    void databaseFailureRollsBackChunkAndRecordsInterruptionWithoutMaskingCause() throws Exception {
        register();
        when(records.progress(9L, "u", 100, 0)).thenReturn(1);
        when(records.interrupt(9L, "u")).thenReturn(1);
        AtomicInteger attempts = new AtomicInteger();
        var failure = new DataAccessResourceFailureException("写入失败");
        when(bills.insert(any(Bill.class))).thenAnswer(call -> {
            if (attempts.incrementAndGet() == 102) {
                throw failure;
            }
            return 1;
        });
        var file = file((HEADER + ROW.repeat(102)).getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.importBills("u", file, "WECHAT", false)).isSameAs(failure);
        var order = inOrder(records, connection);
        order.verify(records).progress(9L, "u", 100, 0);
        order.verify(connection).commit();
        order.verify(connection).rollback();
        order.verify(records).interrupt(9L, "u");
        order.verify(connection).commit();
        verify(records, never()).progress(9L, "u", 102, 1);
    }

    @Test
    void rollbackUsesBatchIdEvenIfAllRowsAlreadyDeleted() {
        ImportRecord record = batch(2);
        when(bills.countImported("u", 9L)).thenReturn(1L);
        service.rollback("u", 9L);
        record.setStatus(3);
        service.rollback("u", 9L);
        verify(records).revoke(9L, "u");
        verify(bills).deleteImported("u", 9L);
        verify(bills, never()).deleteLegacyImport(any(), any());
    }

    @Test
    void onlyLegacyBatchMayUseRequestPrefix() {
        ImportRecord record = batch(1);
        service.rollback("u", 9L);
        record.setFileSha256("new-file");
        service.rollback("u", 9L);
        verify(bills).deleteLegacyImport("u", 9L);
    }

    @Test
    void rollbackChecksOwnershipAndRejectsProcessing() {
        batch(0);
        assertThat(assertThrows(BizException.class, () -> service.rollback("other", 9L)).getCode()).isEqualTo(403);
        assertThat(assertThrows(BizException.class, () -> service.rollback("u", 9L)).getCode()).isEqualTo(400);
        verifyNoInteractions(bills);
    }

    private void register() {
        when(records.lockOwner("u")).thenReturn(1L);
        // 首次导入查无记录时 MyBatis 返回 null，Mockito 对 Long 的默认值是 0L。
        when(records.findActive(eq("u"), eq("WECHAT"), anyString())).thenReturn(null);
        when(records.insert(any(ImportRecord.class))).thenAnswer(call -> {
            call.<ImportRecord>getArgument(0).setId(9L);
            return 1;
        });
    }

    private ImportRecord batch(int status) {
        ImportRecord record = new ImportRecord();
        record.setOpenid("u");
        record.setStatus(status);
        when(records.lockById(9L)).thenReturn(record);
        when(records.revoke(9L, "u")).thenReturn(1);
        return record;
    }

    private String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private MockMultipartFile file(byte[] bytes) {
        return new MockMultipartFile("file", "bill.csv", "text/csv", bytes);
    }
}
