package com.smartledger.service.impl;

import com.smartledger.ai.parse.ParseResultCache;
import com.smartledger.common.exception.BizException;
import com.smartledger.dto.request.AliasSaveRequest;
import com.smartledger.dto.request.AliasUpdateRequest;
import com.smartledger.dto.request.BudgetSaveRequest;
import com.smartledger.dto.request.SavingsAmountRequest;
import com.smartledger.dto.request.SavingsGoalSaveRequest;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.entity.AliasDict;
import com.smartledger.entity.Bill;
import com.smartledger.entity.BillTemplate;
import com.smartledger.entity.Budget;
import com.smartledger.entity.SavingsGoal;
import com.smartledger.mapper.AliasDictMapper;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.BillTemplateMapper;
import com.smartledger.mapper.BudgetMapper;
import com.smartledger.mapper.SavingsGoalMapper;
import com.smartledger.service.BillReferenceValidator;
import com.smartledger.service.DictService;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Update;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AtomicWriteTest {

    private final SavingsGoalMapper goals = mock(SavingsGoalMapper.class);
    private final DictService dict = mock(DictService.class);
    private final SavingsServiceImpl savings = new SavingsServiceImpl(goals, dict);
    private final BillMapper bills = mock(BillMapper.class);
    private final AliasDictMapper aliases = mock(AliasDictMapper.class);
    private final AliasServiceImpl aliasService = new AliasServiceImpl(aliases, dict, new BillReferenceValidator(dict), mock(ParseResultCache.class));

    @Test
    void savingsSqlComputesStatusFromOriginalBalanceAndChecksOwnerAndBounds() {
        String deposit = sql(SavingsGoalMapper.class, "deposit");
        String withdraw = sql(SavingsGoalMapper.class, "withdraw");
        for (String statement : List.of(deposit, withdraw)) {
            assertThat(statement).contains("WHERE id = #{id} AND openid = #{openid} AND deleted = 0",
                    "status != 2", ">= target_amount THEN 1 ELSE 0 END");
            assertThat(statement.indexOf("status = CASE")).isLessThan(statement.indexOf("saved_amount ="));
        }
        assertThat(deposit).contains("COALESCE(saved_amount, 0) + #{amount} <= 99999999.99");
        assertThat(withdraw).contains("COALESCE(saved_amount, 0) >= #{amount}");
        assertThat(sql(SavingsGoalMapper.class, "edit")).contains("WHEN status = 2 THEN 2",
                "COALESCE(saved_amount, 0) >= #{targetAmount}").doesNotContain("saved_amount =");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void atomicAmountChangeReturnsFreshBalance(boolean withdraw) {
        SavingsAmountRequest request = amount(withdraw);
        SavingsGoal goal = goal("u");
        goal.setSavedAmount(BigDecimal.TEN);
        when(goals.selectById(1L)).thenReturn(goal);
        when(goals.deposit(1L, "u", BigDecimal.ONE)).thenReturn(1);
        when(goals.withdraw(1L, "u", BigDecimal.ONE)).thenReturn(1);
        assertThat(savings.changeAmount("u", request).getSavedAmount()).isEqualByComparingTo("10");
        var order = inOrder(goals);
        if (withdraw) {
            order.verify(goals).withdraw(1L, "u", BigDecimal.ONE);
        } else {
            order.verify(goals).deposit(1L, "u", BigDecimal.ONE);
        }
        order.verify(goals).selectById(1L);
        verify(goals, never()).updateById(any(SavingsGoal.class));
    }

    @Test
    void failedChangeDistinguishesMissingForeignAbandonedAndAmountLimits() {
        SavingsGoal abandoned = goal("u");
        abandoned.setStatus(2);
        when(goals.selectById(1L)).thenReturn(null, goal("other"), abandoned, goal("u"), goal("u"));
        assertThat(assertThrows(BizException.class, () -> savings.changeAmount("u", amount(true))).getCode()).isEqualTo(404);
        assertThat(assertThrows(BizException.class, () -> savings.changeAmount("u", amount(true))).getCode()).isEqualTo(403);
        assertThatThrownBy(() -> savings.changeAmount("u", amount(true))).hasMessageContaining("已放弃");
        assertThatThrownBy(() -> savings.changeAmount("u", amount(true))).hasMessageContaining("超过已存金额");
        assertThatThrownBy(() -> savings.changeAmount("u", amount(false))).hasMessageContaining("99999999.99");
    }

    @Test
    void invalidGoalReferencesNeverReachUpdate() {
        SavingsGoalSaveRequest request = new SavingsGoalSaveRequest();
        request.setTitle("旅行");
        request.setId(1L);
        request.setDueDate("2026-02-30");
        assertThrows(BizException.class, () -> savings.update("u", request));
        request.setCategoryCode("unknown");
        assertThatThrownBy(() -> savings.update("u", request)).hasMessageContaining("分类不存在");
        verifyNoInteractions(goals);
    }

    @Test
    void templateIncrementFailureStopsUseAndEditsNeverOverwriteCounters() {
        BillTemplateMapper templates = mock(BillTemplateMapper.class);
        BillTemplate template = new BillTemplate();
        template.setOpenid("u");
        template.setCategoryCode("food");
        template.setPayChannelCode("cash");
        template.setBillType(0);
        when(dict.getCategory("food")).thenReturn(new DictItemDTO("FOOD", "餐饮", 0, 1, null, 1, null));
        when(dict.getChannel("cash")).thenReturn(new DictItemDTO("CASH", "现金", null, 1, null, null, null));
        when(templates.selectById(1L)).thenReturn(template);
        when(bills.insert(any(Bill.class))).thenReturn(1);
        var service = new TemplateServiceImpl(templates, bills, dict, new BillReferenceValidator(dict));
        assertThrows(BizException.class, () -> service.use("u", 1L));
        verify(bills).insert(argThat((Bill bill) -> "FOOD".equals(bill.getCategoryCode())
                && "CASH".equals(bill.getPayChannelCode())));
        verify(templates).incrementUse(1L, "u");
        assertThat(sql(BillTemplateMapper.class, "incrementUse")).contains("COALESCE(use_count, 0) + 1");
        assertThat(sql(BillTemplateMapper.class, "edit")).doesNotContain("use_count");
        assertThat(sql(AliasDictMapper.class, "edit")).doesNotContain("hit_count");
    }

    @Test
    void aliasMatchIncrementsOnlyTheCounter() {
        AliasDict alias = alias();
        when(aliases.selectList(any())).thenReturn(List.of(alias));
        when(aliases.incrementHit(1L, "u")).thenReturn(1);
        assertThat(aliasService.resolve("u", "早餐").getHitCount()).isEqualTo(1);
        verify(aliases).incrementHit(1L, "u");
        assertThat(sql(AliasDictMapper.class, "incrementHit")).contains("COALESCE(hit_count, 0) + 1")
                .doesNotContain("keyword =", "target_code =");
    }

    @Test
    void duplicateAliasesAreBusinessErrorsOnCreateAndEdit() {
        when(dict.getCategory("FOOD")).thenReturn(new DictItemDTO("FOOD", "餐饮", 0, 1, null, 1, null));
        when(aliases.insert(any(AliasDict.class))).thenThrow(new DuplicateKeyException("duplicate"));
        when(aliases.selectById(1L)).thenReturn(alias());
        when(aliases.edit(any())).thenThrow(new DuplicateKeyException("duplicate"));
        AliasSaveRequest add = new AliasSaveRequest();
        add.setKeyword("早餐");
        add.setTargetType(1);
        add.setTargetCode("FOOD");
        AliasUpdateRequest edit = new AliasUpdateRequest();
        edit.setAliasId(1L);
        edit.setKeyword("早餐");
        edit.setTargetType(1);
        edit.setTargetCode("FOOD");
        for (BizException ex : List.of(assertThrows(BizException.class, () -> aliasService.create("u", add)),
                assertThrows(BizException.class, () -> aliasService.update("u", edit)))) {
            assertThat(ex.getCode()).isEqualTo(400);
            assertThat(ex.getMessage()).isEqualTo("该别名已存在");
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void budgetUsesOneAtomicUpsert(int affected) throws Exception {
        BudgetMapper budgets = mock(BudgetMapper.class);
        when(budgets.upsert(any())).thenReturn(affected);
        BudgetSaveRequest request = new BudgetSaveRequest();
        request.setBudgetMonth("2026-02");
        request.setAmount(BigDecimal.TEN);
        new BudgetServiceImpl(budgets, bills, dict).save("u", request);
        verify(budgets).upsert(argThat(b -> "u".equals(b.getOpenid()) && "".equals(b.getCategoryCode())));
        assertThat(BudgetMapper.class.getMethod("upsert", Budget.class).getAnnotation(Insert.class).value()[0])
                .contains("openid, budget_month, category_code", "ON DUPLICATE KEY UPDATE");
    }

    private String sql(Class<?> mapper, String name) {
        String sql = Arrays.stream(mapper.getMethods()).filter(method -> method.getName().equals(name))
                .findFirst().orElseThrow().getAnnotation(Update.class).value()[0];
        assertThat(sql).contains("id = #{id} AND openid = #{openid}");
        return sql;
    }

    private SavingsAmountRequest amount(boolean withdraw) {
        SavingsAmountRequest request = new SavingsAmountRequest();
        request.setId(1L);
        request.setAmount(BigDecimal.ONE);
        request.setWithdraw(withdraw);
        return request;
    }

    private SavingsGoal goal(String owner) {
        SavingsGoal goal = new SavingsGoal();
        goal.setStatus(0);
        goal.setOpenid(owner);
        goal.setTargetAmount(BigDecimal.TEN);
        return goal;
    }

    private AliasDict alias() {
        AliasDict alias = new AliasDict();
        alias.setId(1L);
        alias.setOpenid("u");
        alias.setKeyword("早餐");
        return alias;
    }
}
