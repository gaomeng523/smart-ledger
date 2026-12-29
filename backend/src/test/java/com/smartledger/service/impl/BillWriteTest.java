package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.request.BillSaveRequest;
import com.smartledger.dto.request.BillUpdateRequest;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.entity.Bill;
import com.smartledger.mapper.BillMapper;
import com.smartledger.service.BillReferenceValidator;
import com.smartledger.service.DictService;
import com.smartledger.service.InsightService;
import com.smartledger.service.SubscriptionService;
import jakarta.validation.Validation;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.util.List;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

class BillWriteTest {

    private final BillMapper bills = mock(BillMapper.class);
    private final SubscriptionService subscriptions = mock(SubscriptionService.class);
    private final InsightService insights = mock(InsightService.class);
    private final DictService dict = mock(DictService.class);
    private final Connection connection = mock(Connection.class);
    private final BillSaveRequest save = new BillSaveRequest();
    private final Bill existing = new Bill();
    private BillServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), Bill.class);
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(connection);
        service = new BillServiceImpl(bills, dict, new BillReferenceValidator(dict), null, insights, null, subscriptions,
                new TransactionTemplate(new DataSourceTransactionManager(source)));
        DictItemDTO category = new DictItemDTO("FOOD", "餐饮", 0, 1, null, 1, null);
        when(dict.getCategory("FOOD")).thenReturn(category);
        when(dict.getChannel("CASH")).thenReturn(new DictItemDTO("CASH", "现金", null, 1, null, null, null));
        existing.setId(8L);
        existing.setOpenid("alice");
        existing.setCategoryCode("FOOD");
        existing.setBillType(0);
        save.setRequestId("key");
        save.setCategoryCode("FOOD");
        save.setPayChannelCode("CASH");
        save.setAmount(BigDecimal.TEN);
        save.setRecordDate("2026-01-02");
        save.setForce(true);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void historicalKeyNeverReinsertsEvenWhenDeleted(int deleted) {
        existing.setDeleted(deleted);
        when(bills.findByRequestId("alice", "key")).thenReturn(existing);
        var result = service.save("alice", save);
        assertThat(result.getBillId()).isEqualTo(8L);
        assertThat(result.isDuplicated()).isTrue();
        assertThat(result.getInsights()).isEmpty();
        verify(bills, never()).insert(any(Bill.class));
        verifyNoInteractions(subscriptions, insights, connection);
    }

    @Test
    void concurrentWinnerIsReadOnlyAfterRollback() throws Exception {
        when(bills.findByRequestId("alice", "key")).thenReturn(null, existing);
        when(bills.insert(any(Bill.class))).thenThrow(new DuplicateKeyException("uk_openid_request_id"));
        var result = service.save("alice", save);
        assertThat(result.isDuplicated()).isTrue();
        assertThat(result.getBillId()).isEqualTo(8L);
        var order = inOrder(bills, connection);
        order.verify(bills).insert(any(Bill.class));
        order.verify(connection).rollback();
        order.verify(bills).findByRequestId("alice", "key");
        verifyNoInteractions(subscriptions, insights);
    }

    @Test
    void unrelatedConflictIsNotReportedAsSuccess() {
        when(bills.insert(any(Bill.class))).thenThrow(new DuplicateKeyException("other"));
        assertThrows(DuplicateKeyException.class, () -> service.save("alice", save));
    }

    @Test
    void sameKeyDifferentOwnerCommitsBeforeBothPostActionsFail() throws Exception {
        when(bills.findByRequestId("bob", "key")).thenReturn(existing);
        when(bills.insert(any(Bill.class))).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            call.<Bill>getArgument(0).setId(9L);
            return 1;
        });
        when(subscriptions.consumeBill(eq("alice"), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            throw new IllegalStateException("续费失败");
        });
        when(insights.afterSave("alice", 9L)).thenThrow(new IllegalStateException("洞察失败"));
        var result = service.save("alice", save);
        assertThat(result.isDuplicated()).isFalse();
        assertThat(result.getInsights()).isEmpty();
        var order = inOrder(connection, subscriptions, insights);
        order.verify(connection).commit();
        order.verify(subscriptions).consumeBill(eq("alice"), any());
        order.verify(insights).afterSave("alice", 9L);
        verify(connection, never()).rollback();
    }

    @Test
    void changingOnlyDirectionMustStillMatchCategory() {
        when(bills.lockById(8L)).thenReturn(existing);
        BillUpdateRequest request = new BillUpdateRequest();
        request.setBillId(8L);
        request.setBillType(1);
        assertThat(assertThrows(BizException.class, () -> service.update("alice", request)).getCode()).isEqualTo(400);
        verify(bills, never()).update(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void explicitEmptyTagsAndRemarkAreClearedWithoutWritingOtherFields() {
        when(bills.lockById(8L)).thenReturn(existing);
        when(bills.update(isNull(), any())).thenReturn(1);
        BillUpdateRequest request = new BillUpdateRequest();
        request.setBillId(8L);
        request.setTags(List.of());
        request.setRemark("");
        service.update("alice", request);
        ArgumentCaptor<LambdaUpdateWrapper<Bill>> patch = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(bills).update(isNull(), patch.capture());
        assertThat(patch.getValue().getSqlSet()).contains("tags=", "remark=").doesNotContain("amount", "category_code");
        assertThat(patch.getValue().getSqlSegment()).contains("id =", "openid =", "deleted =");
        assertThat(patch.getValue().getParamNameValuePairs().values()).contains("alice", 8L, 0, null);
    }

    @Test
    void checksUpdateConstraintsWithoutRequiringUnchangedFields() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            BillUpdateRequest request = new BillUpdateRequest();
            request.setBillId(8L);
            assertThat(validator.validate(request)).isEmpty();
            request.setAmount(new BigDecimal("0.001"));
            request.setBillType(2);
            request.setSource(7);
            request.setConfidence(new BigDecimal("1.1"));
            request.setRecordText("x".repeat(501));
            request.setRemark("x".repeat(256));
            request.setImageUrl("x".repeat(256));
            assertThat(validator.validate(request)).hasSize(8);
        }
    }
}
