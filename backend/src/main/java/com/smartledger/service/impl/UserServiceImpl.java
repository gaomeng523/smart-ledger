package com.smartledger.service.impl;

import com.smartledger.ai.parse.ParseResultCache;
import com.smartledger.service.ImageStorageService;
import com.smartledger.service.UserDataResetHandler;
import com.smartledger.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 用户数据服务实现：按 openid 清空记账数据，账号、分类与支付渠道字典不受影响。
 */
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final List<UserDataResetHandler> resetHandlers;
    private final ImageStorageService imageStorageService;
    private final ParseResultCache parseCache;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void reset(String openid) {
        // 1. 按账单、规划、AI 的顺序加入同一事务，任一清理失败都向外抛出。
        for (UserDataResetHandler handler : resetHandlers) {
            handler.reset(openid);
        }

        // 2. 事务内收回图片访问权，提交后才删除磁盘文件并失效解析缓存。
        imageStorageService.reset(openid);
        parseCache.invalidateAfterCommit(openid);
    }
}
