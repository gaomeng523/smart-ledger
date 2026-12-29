# 萌萌记账 · smart-ledger

![Java 17](https://img.shields.io/badge/Java-17-22619e) ![Spring Boot 3.2](https://img.shields.io/badge/Spring_Boot-3.2-338449) [![CI](https://github.com/gaomeng523/smart-ledger/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/gaomeng523/smart-ledger/actions/workflows/ci.yml?query=branch%3Amain)

一个面向个人的智能记账系统，前端是微信小程序，后端用 Spring Boot。可以一句话记多笔账，也可以拍照识别小票。想查账时，直接问「这个月吃饭花了多少？」就行。

小程序已经上线。想试试的话，把下面这行复制到微信，发给文件传输助手，点开就能用。

```text
#小程序://萌萌记账/58jcg0yiun13KKB
```

[系统架构](#系统架构) · [问答流程](#账单问答) · [评测报告](docs/evaluation.md) · [快速开始](#快速开始) · [文档索引](docs/README.md)

## 核心实现

- **问句和账单分流**　「12 月吃饭花了多少」进入查询，「12 月 1 日午饭 30 元」进入记账。[分流规则](miniprogram/utils/ask-text.js)与[回归用例](tests/ask-text.test.js)覆盖日期、金额和排行。
- **按用户隔离数据**　查询由服务端编译，执行时绑定登录用户。保存账单时用用户与请求 ID 的联合唯一索引处理重试，遇到并发冲突后在事务外回读。[写入实现](backend/src/main/java/com/smartledger/service/impl/BillServiceImpl.java)
- **分类对照实验**　108 条离线样本中，单模型分类正确 88 条，增加 Top-3 检索后首测正确 102 条，复测正确 99 条。[样本与耗时](docs/evaluation.md)
- **回归验证**　[持续集成](.github/workflows/ci.yml)运行后端测试、打包和小程序检查。当前后端基线为 203 个测试用例。

## 运行截图

比如输入「早餐 12，打车 32，午饭 25」，小程序会拆成 3 笔，合计 69 元。保存后，在日历里能查到每笔明细，统计页里能看到餐饮花了 37 元，交通花了 32 元。

| 一句话记多笔 | 日历查账 | 收支统计 | 账本与工具 |
| :---: | :---: | :---: | :---: |
| [![识别早餐、打车、午饭三笔支出，可逐笔修改](docs/screenshots/entry.png)](docs/screenshots/entry.png) | [![12 月 23 日的三笔账单合计 69 元](docs/screenshots/calendar.png)](docs/screenshots/calendar.png) | [![餐饮支出 37 元，交通支出 32 元](docs/screenshots/stats.png)](docs/screenshots/stats.png) | [![月度报告、账单导入导出、订阅与储蓄管理](docs/screenshots/mine.png)](docs/screenshots/mine.png) |

## 系统架构

```mermaid
flowchart TB
    W["微信小程序"] --> N["Nginx · HTTPS"]
    N --> S["Spring Boot · JWT 鉴权"]
    S --> B["账单管理、导入、预算与统计"]
    S --> P["文本解析与小票识别"]
    P --> F["规则解析与缓存"]
    P --> L["DeepSeek · 可选 RAG 示例"]
    P --> V["Qwen-VL · 小票识别"]
    P --> D["账单草稿"]
    D -->|用户确认| B
    S --> Q["账单问答 · Intent JSON"]
    Q --> C["参数化 SQL 编译与校验"]
    C -->|只读| M[("MySQL 8")]
    B --> M
```

## 账单问答

```mermaid
flowchart TD
    Q["这个月吃饭花了多少？"] --> M["模型输出 Intent JSON"]
    M --> I{"严格反序列化为 AskQueryIntent"}
    I -->|通过| C["AskSqlCompiler 校验口径并编译参数化 SQL"]
    C --> G{"SqlGuard 编译后校验、执行前复查"}
    I -->|拒绝| X["终止查询"]
    G -->|拒绝| X
    G -->|通过| E["BillQueryExecutor 绑定登录用户 openid<br/>只读事务 · 3 秒超时 · 最多 200 行"]
    E --> R["只保留允许返回的字段"]
    R --> A["生成中文回答，超时或失败时用结果模板兜底"]
```

第一版让模型直接生成 SQL，后端再检查语句。现在模型只描述要查什么，后端决定如何查询。例如「这个月吃饭花了多少」对应本月、餐饮、支出求和。按一级分类查询时，编译器默认把它的二级分类也算进去。

向 `POST /api/ai/ask` 发送 `{"question": "这个月吃饭花了多少"}`，接口会返回中文回答、执行的 SQL、查询结果和耗时。

- [AskSqlCompiler](backend/src/main/java/com/smartledger/ai/ask/AskSqlCompiler.java) 拒绝未知字段、重复键和尾随内容。即使模型在 JSON 中多写了 `sql` 或 `openid`，请求也会在执行前被拒绝。
- [SqlGuard](backend/src/main/java/com/smartledger/ai/ask/SqlGuard.java) 只接受针对 `bill` 表的单表只读查询，检查用户隔离和逻辑删除条件。[执行器](backend/src/main/java/com/smartledger/ai/ask/BillQueryExecutor.java)复查后才绑定当前用户身份。

在 32 笔模拟账单的 60 道基准题中，v2 查询和回答均命中预期数值，其中 8 题由模板兜底。数值命中不能证明日期、类别等语义都正确。另设 6 道数字专项题，修复「超过」与「至少」的边界后，数值命中从 5 题增至 6 题。[评测方法与复现步骤](docs/evaluation.md#问答评测)

<details>
<summary>展开全部记账功能</summary>

## 功能

- **AI 快速记账**　输入「午饭 30 微信」，自动识别金额、收支类型、分类、支付渠道和日期，保存前可以修改
- **一句话多笔**　自动拆分多笔收支，可以逐笔修改，核对后点「全部存入」
- **拍照识小票**　上传小票或支付截图，识别金额、商户、日期和分类
- **检索增强分类**　从示例库里找出相似的记账记录，供模型分类时参考
- **智能账单问答**　可以问「这个月吃饭花了多少」「这个月比上个月多花了多少」
- **日历账单**　按日聚合收支，支持按类型、分类筛选与本月汇总
- **分类统计**　9 个支出一级分类 + 5 个收入一级分类，共 54 个二级分类，支持按一级汇总并下钻查看二级明细
- **预算管理**　月度预算与分类预算，超支预警
- **周期订阅**　房租、会员费等固定扣费提醒
- **心愿储蓄**　设定目标金额与计划日期，记录存取进度
- **记账模板**　把常记的账存为模板，一键复用
- **资产管理**　手工录入账户余额，本机保存
- **其他功能**　账单图片上传、CSV 导入导出、消费洞察、分类别名映射

</details>

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 17、Spring Boot 3.2.5、MyBatis-Plus 3.5.7、JJWT 0.12.5、Caffeine、Bean Validation |
| 数据库 | MySQL 8（utf8mb4） |
| AI | DeepSeek（文本解析、账单问答）、Qwen-VL（拍照识别）、text-embedding-v4（检索增强） |
| 前端 | 微信小程序原生（WXML / WXSS / JavaScript），自定义组件、深色主题 |
| 部署 | Nginx（HTTPS 反向代理）+ systemd + 腾讯云轻量服务器 |

## 快速开始

### 1. 初始化数据库

```bash
mysql -uroot -p -e "CREATE DATABASE smart_ledger DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql --default-character-set=utf8mb4 -uroot -p smart_ledger < "backend/src/main/resources/db/schema.sql"
mysql --default-character-set=utf8mb4 -uroot -p smart_ledger < "backend/src/main/resources/db/data.sql"
```

导入后 `category` 应有 68 条（14 个一级 + 54 个二级），`pay_channel` 5 条。

从旧版升级时，先备份数据库并暂停写入，核对库名后按 [V5 增量迁移脚本](backend/src/main/resources/db/migration_v5_refactor.sql)更新表结构。新建库跳过这一步。

### 2. 启动后端

在 `backend/src/main/resources/` 下创建 `application-local.yml`，填入本地数据库账号和密码。这个文件已加入 `.gitignore`。

```yaml
spring:
  datasource:
    username: "本地数据库用户名"
    password: "本地数据库密码"
smartledger:
  wx:
    mock-enabled: true      # 本地调试用模拟登录
  ai:
    enabled: false          # 先用本地规则记账
    rag:
      enabled: false
  vision:
    enabled: false
```

```bash
cd backend
sh ./mvnw spring-boot:run
# Windows PowerShell 用 .\mvnw.cmd spring-boot:run
```

想试用 AI 功能时，把对应的 `enabled` 改为 `true`，并按下方的环境变量表配置密钥。

服务默认监听 `8080`，可以用 `curl http://localhost:8080/api/health` 检查是否启动成功。

### 3. 运行小程序

1. 微信开发者工具导入 `miniprogram`
2. 开发版默认使用 `http://127.0.0.1:8080`，真机联调时将 [dev 地址](miniprogram/config/env.js) 临时改为电脑的局域网地址。体验版与正式版自动选择线上 HTTPS 接口。
3. 仅在本地调试时勾选「不校验合法域名」。上传前核对候选版本号，正式版优先展示微信提供的版本。

## 目录结构

```
.
├── .github/workflows/ci.yml       后端测试与打包、小程序语法检查
├── backend/                       Spring Boot 后端
│   ├── src/main/java/com/smartledger/
│   │   ├── SmartLedgerApplication.java
│   │   ├── controller/            HTTP 接口
│   │   ├── service/               服务接口、登录与鉴权、图片存储、解析日志等基础服务
│   │   │   └── impl/              业务实现、筛选与解析辅助类、用户数据清理处理器
│   │   ├── mapper/                MyBatis-Plus 数据访问接口
│   │   ├── entity/                数据库实体
│   │   ├── dto/                   request/ 请求与 response/ 响应
│   │   ├── converter/             账单对象转换
│   │   ├── interceptor/           JWT 鉴权拦截器
│   │   ├── ai/
│   │   │   ├── parse/             账单解析、提示词、校验、缓存与限流
│   │   │   ├── client/            文本与视觉模型客户端、调用超时与重试
│   │   │   ├── ask/               智能问答、只读 SQL 校验与参数化执行
│   │   │   ├── rag/               示例库加载、余弦召回与失败降级
│   │   │   ├── eval/              解析与问答评测、评测环境校验
│   │   │   └── dto/               内部模型交互对象
│   │   ├── config/                全局配置、属性绑定与生产环境校验
│   │   └── common/                常量、枚举、异常、统一响应与工具类
│   ├── src/main/resources/
│   │   ├── ai/                    检索示例库与评测集（JSONL）
│   │   ├── db/                    建表、字典数据与迁移脚本
│   │   └── application*.yml       多环境配置
│   ├── src/test/                  分层测试、接口契约与事务测试
│   └── tools/eval/                评测集生成脚本与历史报告
├── miniprogram/                   微信小程序
│   ├── pages/                     15 个页面，仅 bill/ 分为 list/ 和 detail/
│   ├── components/                账单表单、分类选择器、抽屉等组件
│   ├── custom-tab-bar/            自定义底部导航
│   ├── api/                       后端接口调用
│   ├── assets/                    静态资源
│   ├── store/                     共享状态
│   ├── utils/                     请求封装、登录鉴权、存储与格式化
│   └── config/                    环境、接口地址与常量
├── deploy/                        部署套件
│   ├── assets/                    应用图标
│   ├── nginx/                     HTTPS 与反向代理
│   ├── systemd/                   服务单元文件
│   ├── env/                       环境变量模板
│   └── server-setup.sh            服务器初始化脚本
├── tests/                         小程序问句分流回归测试
└── docs/                          需求、设计、接口与测试文档
```

后端按 Controller、Service、Mapper 三层组织。共 17 个 REST 控制器、47 个接口、12 个 Mapper。日历和统计页通过 `GET /api/bill/stat/daily` 获取筛选后的逐日收支和月度汇总，明细分页不影响统计结果。

## 环境变量

生产环境（`prod`）通过环境变量配置，详见[配置模板](deploy/env/smart-ledger.env.example)。

| 变量 | 说明 |
|---|---|
| `JWT_SECRET` | JWT 签名密钥，建议 `openssl rand -base64 48` 生成 |
| `WX_APP_ID` / `WX_APP_SECRET` | 微信小程序 AppID / AppSecret（18 位 / 32 位） |
| `DEEPSEEK_API_KEY` | DeepSeek 密钥，用于文字解析和账单问答 |
| `DASHSCOPE_API_KEY` | 用于小票识别和向量检索 |
| `AI_ENABLED` | 设为 `true` 开启模型解析和问答，关闭时用本地规则记账 |
| `VISION_ENABLED` | 拍照识别开关 |
| `AI_RAG_ENABLED` | 检索增强开关，需配置 `DASHSCOPE_API_KEY` |
| `SPRING_DATASOURCE_URL` | 数据库 JDBC 地址。使用模板中的 `DB_HOST`、`DB_PORT` 和 `DB_NAME` 时，需在部署配置中用它们拼出该地址 |
| `DB_USERNAME` / `DB_PASSWORD` | 数据库账号密码 |
| `UPLOAD_DIR` | 账单图片存放目录 |

## 部署

`deploy/` 里有服务器初始化脚本、systemd 服务文件和 Nginx 配置示例。部署前请先按自己的域名和证书路径调整配置。

```bash
# 1. 在仓库根目录打包，将 jar 上传到服务器的 /opt/smart-ledger/
(cd backend && sh ./mvnw clean package)

# 2. 在服务器上准备环境变量，填好配置后再运行初始化脚本
mkdir -p /etc/smart-ledger
cp -n deploy/env/smart-ledger.env.example /etc/smart-ledger/env
chmod 600 /etc/smart-ledger/env

# 3. 把服务文件和初始化脚本放在同一目录
cp deploy/systemd/smart-ledger.service deploy/
bash deploy/server-setup.sh

# 4. 初始化数据库后启动服务，配置 HTTPS 反向代理
systemctl enable --now smart-ledger
cp deploy/nginx/*.conf /etc/nginx/conf.d/
nginx -t && systemctl reload nginx
```

## 安全约定

- 密钥一律走环境变量或本地私有配置文件，仓库中只保留 `*.example` 模板
- `application-local.yml`、`application-prod.yml`、证书私钥、`project.private.config.json`、`uploads/` 均在 `.gitignore` 中
- 生产部署时，建议让后端 8080 端口只监听本机，通过 Nginx 对外提供 HTTPS 服务

## 文档

[文档索引](docs/README.md)汇总当前实现、测试命令和历史设计。

## License

[MIT License](LICENSE)
