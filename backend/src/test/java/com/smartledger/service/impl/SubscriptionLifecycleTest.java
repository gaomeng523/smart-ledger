package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.request.SubscriptionUpdateRequest;
import com.smartledger.dto.response.InsightDTO;
import com.smartledger.entity.Bill;
import com.smartledger.entity.Subscription;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.SubscriptionMapper;
import com.smartledger.service.BillReferenceValidator;
import com.smartledger.service.BudgetService;
import com.smartledger.service.DictService;
import com.smartledger.service.SubscriptionService;
import jakarta.validation.Validation;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class SubscriptionLifecycleTest {

    private final BillMapper bills = mock(BillMapper.class);
    private final SubscriptionMapper subs = mock(SubscriptionMapper.class);
    private final DictService dict = mock(DictService.class);
    private final SubscriptionServiceImpl service = new SubscriptionServiceImpl(subs, bills, dict, new BillReferenceValidator(dict));
    private final LocalDate today = LocalDate.now();
    private final Subscription sub = new Subscription();

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), Bill.class);
        sub.setId(1L);
        sub.setOpenid("u");
        sub.setTitle("会员");
        sub.setNextDate(today);
        sub.setCycleDays(30);
        sub.setCategoryCode("FUN");
        sub.setPayChannelCode("CASH");
        sub.setAvgAmount(BigDecimal.TEN);
        sub.setStatus(1);
        when(subs.selectById(1L)).thenReturn(sub);
        when(subs.selectList(any())).thenReturn(List.of(sub));
        when(bills.lockById(2L)).thenReturn(bill(0));
    }

    @Test
    void insightOnlyReadsPreviousMatch() {
        SubscriptionService subscriptions = mock(SubscriptionService.class);
        when(subscriptions.findConsumed("u", 2L)).thenReturn(sub);
        when(bills.selectById(2L)).thenReturn(bill(0));
        var insights = new InsightServiceImpl(bills, mock(BudgetService.class), subscriptions, dict, null, null, null);
        assertThat(insights.afterSave("u", 2L)).extracting(InsightDTO::getType).contains("subscriptionMatched");
        insights.afterSave("u", 2L);
        verify(subscriptions, times(2)).findConsumed("u", 2L);
        verifyNoMoreInteractions(subscriptions);
    }

    @Test
    void repeatConsumptionAdvancesOnlyOnce() {
        when(subs.findConsumed("u", 2L)).thenReturn(null, sub, sub);
        when(subs.advance(sub, "u", 2L, BigDecimal.TEN, today.plusDays(30))).thenReturn(1);
        assertThat(service.consumeBill("u", bill(0))).isSameAs(sub);
        assertThat(service.consumeBill("u", bill(0))).isNull();
        verify(subs).advance(sub, "u", 2L, BigDecimal.TEN, today.plusDays(30));
        String sql = Arrays.stream(SubscriptionMapper.class.getMethods()).filter(m -> m.getName().equals("advance"))
                .findFirst().orElseThrow().getAnnotation(Update.class).value()[0];
        assertThat(sql).contains("id = #{sub.id} AND openid = #{openid} AND deleted = 0 AND status = 1",
                "next_date = #{sub.nextDate}", "last_bill_id IS NULL OR last_bill_id <> #{billId}");
    }

    @Test
    void pausedOrEarlyBillNeverAdvances() {
        sub.setStatus(0);
        assertThat(service.consumeBill("u", bill(0))).isNull();
        sub.setStatus(1);
        sub.setNextDate(today.plusDays(11));
        assertThat(service.consumeBill("u", bill(0))).isNull();
        verify(subs, never()).advance(any(), any(), any(), any(), any());
    }

    @Test
    void lostConditionalUpdateDoesNotClaimAMatch() {
        assertThat(service.consumeBill("u", bill(0))).isNull();
        verify(subs).advance(sub, "u", 2L, BigDecimal.TEN, today.plusDays(30));
    }

    @Test
    void toggleOnlyWritesStatusAndPartialEditFails() {
        SubscriptionUpdateRequest request = new SubscriptionUpdateRequest();
        request.setId(1L);
        request.setStatus(0);
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(request)).isEmpty();
        }
        when(subs.setStatus(1L, "u", 0)).thenReturn(1);
        service.update("u", request);
        verify(subs).setStatus(1L, "u", 0);
        request.setTitle("新名称");
        assertThrows(BizException.class, () -> service.update("u", request));
        verify(subs, never()).edit(any());
        request.setAvgAmount(BigDecimal.TEN);
        request.setCycleDays(90);
        request.setNextDate(today.toString());
        when(subs.edit(sub)).thenReturn(1);
        service.update("u", request);
        verify(subs).edit(sub);
    }

    @Test
    @SuppressWarnings("unchecked")
    void annualWindowIncludesTwoCyclesAndExcludesFutureDates() {
        when(subs.selectList(any())).thenReturn(List.of());
        when(bills.selectList(any())).thenReturn(List.of(bill(780), bill(390), bill(0)));
        var result = service.suggest("u");
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getCycleDays()).isEqualTo(365);
        ArgumentCaptor<LambdaQueryWrapper<Bill>> wrapper = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(bills).selectList(wrapper.capture());
        assertThat(wrapper.getValue().getSqlSegment()).contains("record_date >=", "record_date <=");
        assertThat(wrapper.getValue().getParamNameValuePairs().values()).contains(today, today.minusDays(780));
    }

    @Test
    void suppressesExistingAndInactiveShortCycles() {
        when(bills.selectList(any())).thenReturn(List.of(bill(30), bill(0)));
        assertThat(service.suggest("u")).isEmpty();
        when(subs.selectList(any())).thenReturn(List.of());
        when(bills.selectList(any())).thenReturn(List.of(bill(400), bill(370)));
        assertThat(service.suggest("u")).isEmpty();
        when(bills.selectList(any())).thenReturn(List.of(bill(90), bill(0)));
        assertThat(service.suggest("u").get(0).getCycleDays()).isEqualTo(90);
    }

    private Bill bill(int daysAgo) {
        Bill bill = new Bill();
        bill.setOpenid("u");
        bill.setId(2L);
        bill.setBillType(0);
        bill.setCategoryCode("FUN");
        bill.setPayChannelCode("CASH");
        bill.setAmount(BigDecimal.TEN);
        bill.setRecordDate(today.minusDays(daysAgo));
        return bill;
    }
}
