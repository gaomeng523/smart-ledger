package com.smartledger.service;

/**
 * 用户重置的域内清理契约。实现类按顺序加入调用方事务，只清理指定用户的数据。
 */
public interface UserDataResetHandler {

    void reset(String openid);
}
