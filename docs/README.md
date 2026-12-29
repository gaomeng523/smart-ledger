# 萌萌记账开发文档

[项目首页](../README.md) · [本地运行](../README.md#快速开始) · [部署](../README.md#部署) · [评测与复现](evaluation.md)

## 当前实现

| 任务 | 入口 |
| --- | --- |
| 建立 MySQL 8 测试库 | 依次执行[表结构](../backend/src/main/resources/db/schema.sql)和[字典数据](../backend/src/main/resources/db/data.sql) |
| 升级 V4 存量库 | 先备份、暂停写入并核对库名，再执行 [V5 迁移](../backend/src/main/resources/db/migration_v5_refactor.sql) |
| 查看接口与数据隔离 | [控制器](../backend/src/main/java/com/smartledger/controller) · [账单服务](../backend/src/main/java/com/smartledger/service/impl/BillServiceImpl.java) |
| 理解自然语言查账 | [分流](../miniprogram/utils/ask-text.js) · [意图编译与执行](../backend/src/main/java/com/smartledger/ai/ask) |
| 核对可见界面 | [小程序页面](../miniprogram/pages) · [真机截图](screenshots) |

## 回归测试

在仓库根目录执行 `node --test tests/ask-text.test.js`。进入 `backend` 后执行 `sh ./mvnw test`，Windows 使用 `.\mvnw.cmd test`。评测需要单独准备测试库，具体见[评测说明](evaluation.md)。

## 历史设计

[早期需求、原型、迭代计划和 UI 复盘](history/00-文档索引.md)保留了 MySQL 5.6 的兼容性说明与旧页面设计，仅供追溯。[原设计总览](history/08-项目文档总览.md) · [UI 改进记录](history/09-UI改进建议总结.md)
