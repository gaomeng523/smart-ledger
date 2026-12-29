package com.smartledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.smartledger.entity.Budget;
import com.smartledger.entity.SavingsGoal;
import com.smartledger.entity.Subscription;
import com.smartledger.mapper.BudgetMapper;
import com.smartledger.mapper.SavingsGoalMapper;
import com.smartledger.mapper.SubscriptionMapper;
import com.smartledger.service.UserDataResetHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 逻辑删除订阅、储蓄目标，清除预算。 */
@Component
@Order(20)
@RequiredArgsConstructor
public class PlanDataResetHandler implements UserDataResetHandler {

    private final SubscriptionMapper subscriptionMapper;
    private final SavingsGoalMapper savingsGoalMapper;
    private final BudgetMapper budgetMapper;

    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void reset(String openid) {
        subscriptionMapper.delete(new LambdaQueryWrapper<Subscription>().eq(Subscription::getOpenid, openid));
        savingsGoalMapper.delete(new LambdaQueryWrapper<SavingsGoal>().eq(SavingsGoal::getOpenid, openid));
        budgetMapper.delete(new LambdaQueryWrapper<Budget>().eq(Budget::getOpenid, openid));
    }
}
