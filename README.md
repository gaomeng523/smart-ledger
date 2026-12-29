# 萌萌记账 · smart-ledger

[![CI](https://github.com/gaomeng523/smart-ledger/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/gaomeng523/smart-ledger/actions/workflows/ci.yml?query=branch%3Amain)

一个面向个人的智能记账系统，前端是微信小程序，后端用 Spring Boot。可以一句话记多笔账，也可以拍照识别小票。想查账时，直接问「这个月吃饭花了多少？」就行。

小程序已经上线，目前有 40 多位用户。想试试的话，把下面这行复制到微信，发给文件传输助手，点开就能用。

```text
#小程序://萌萌记账/58jcg0yiun13KKB
```

## 运行截图

比如输入「早餐 12，打车 32，午饭 25」，小程序会拆成 3 笔，合计 69 元。保存后，在日历里能查到每笔明细，统计页里能看到餐饮花了 37 元，交通花了 32 元。

| 一句话记多笔 | 日历查账 | 收支统计 | 账本与工具 |
| :---: | :---: | :---: | :---: |
| [![识别早餐、打车、午饭三笔支出，可逐笔修改](docs/screenshots/entry.png)](docs/screenshots/entry.png) | [![12 月 23 日的三笔账单合计 69 元](docs/screenshots/calendar.png)](docs/screenshots/calendar.png) | [![餐饮支出 37 元，交通支出 32 元](docs/screenshots/stats.png)](docs/screenshots/stats.png) | [![月度报告、账单导入导出、订阅与储蓄管理](docs/screenshots/mine.png)](docs/screenshots/mine.png) |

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

## 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Java 17、Spring Boot 3.2.5、MyBatis-Plus 3.5.7、JJWT 0.12.5、Caffeine、Bean Validation |
| 数据库 | MySQL 8（utf8mb4） |
| AI | DeepSeek（文本解析、账单问答）、Qwen-VL（拍照识别）、text-embedding-v4（检索增强） |
| 前端 | 微信小程序原生（WXML / WXSS / JavaScript），自定义组件、深色主题 |
| 部署 | Nginx（HTTPS 反向代理）+ systemd + 腾讯云轻量服务器 |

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
└── docs/                          需求、设计、接口与测试文档
```

后端按 Controller、Service、Mapper 三层组织。共 17 个 REST 控制器、47 个接口、12 个 Mapper。日历和统计页通过 `GET /api/bill/stat/daily` 获取筛选后的逐日收支和月度汇总，明细分页不影响统计结果。

## AI 解析与评测

文本记账有三种解析方式，可以通过环境变量切换。

| 模式 | 说明 |
|---|---|
| 本地规则 | 用关键词和正则表达式解析，不调用模型 |
| 大模型 | DeepSeek 返回结构化数据，后端校验金额、日期和分类等字段 |
| 大模型 + RAG | 先用 `text-embedding-v4` 从示例库里找出相似的记账记录，再交给模型参考，默认最多取 3 条 |

为了看看检索对分类有没有帮助，我用[脚本](backend/tools/eval/gen_eval_dataset.py)为 54 个二级分类各生成了 4 条记账短句。每类 2 条放进[示例库](backend/src/main/resources/ai/rag-bank.jsonl)，另 2 条换个说法用来[测试](backend/src/main/resources/ai/eval-test.jsonl)。所以每组实际测试的是 **108 条**。

下面是 2026 年 11 月 26 日的离线评测结果。各组都用同一批短句，模型组使用 `deepseek-flash`。这些数字只反映这批样本上的表现。

| 解析方式 | 金额正确 | 分类正确（Top-1） | 平均耗时 | P95 耗时 | 平均输入 Token |
|---|---:|---:|---:|---:|---:|
| [本地规则](backend/tools/eval/reports/eval-2026-11-26.json) | 108/108 | 63/108（58.33%） | 3 ms | 1 ms | 0 |
| [大模型](backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 88/108（81.48%） | 1351 ms | 2493 ms | 480 |
| [大模型 + RAG（Top-5）](backend/tools/eval/reports/eval-rag-k5-seq-2026-11-26.json) | 108/108 | 99/108（91.67%） | 1968 ms | 5067 ms | 657 |
| [大模型 + RAG（Top-3）](backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 102/108（94.44%） | 1891 ms | 4393 ms | 596 |
| [Top-3 复测](backend/tools/eval/reports/eval-rag-k3-seq-rerun-2026-11-26.json) | 108/108 | 99/108（91.67%） | 2004 ms | 4496 ms | 596 |

本地规则的数据来自第一轮测试，模型组的数据来自之后的顺序测试。表中模型组的耗时只包括模型调用和结果校验，检索时间单独统计。点击表中各组名称可以查看原始报告。

如果想自己跑一遍，先准备一个独立的测试库，配置好 `SPRING_DATASOURCE_URL`、`DB_USERNAME`、`DB_PASSWORD` 和模型密钥。两组评测命令都在仓库根目录执行，会调用外部模型。请勿连接生产库。

```bash
# 仓库里已有评测集，如需重新生成，可先运行下面这条命令
# python backend/tools/eval/gen_eval_dataset.py
(cd backend && sh ./mvnw package -DskipTests)

# 顺序比较规则、模型和检索增强。把 top-k 改为 5 可对比召回数量。
java -jar backend/target/smart-ledger-backend-1.0.0.jar \
  --spring.profiles.active=dev \
  --spring.main.web-application-type=none \
  --smartledger.eval.enabled=true \
  --smartledger.eval.modes=rules,ai,rag \
  --smartledger.eval.output=eval-report.json \
  --smartledger.ai.enabled=true \
  --smartledger.ai.rag.enabled=true \
  --smartledger.ai.rag.top-k=3
```

### 延迟分析与调优

最初两个模型组是并行跑的，可能会互相影响。后来改成分组顺序跑，并把检索和模型调用分开计时。

- 两次 Top-3 测试中，平均检索耗时分别为 170 ms 和 188 ms，P95 分别为 283 ms 和 457 ms。检索读取超时设为 2.5 秒，超时后直接调用模型。
- 把召回条数从 5 条减到 3 条后，平均输入从 657 个 Token 降到 596 个，少了约 9%。模型调用和校验的 P95 耗时从 5067 ms 降到 4393 ms 和 4496 ms。
- Top-3 第一次分对了 102 条，复测时和 Top-5 一样，都是 99 条。只看这几次结果，还很难说哪种设置分类更准。考虑到 Top-3 用的 Token 更少，测到的 P95 也更低，就把它设成了默认值。

### 三条分类误判复盘（离线评测）

下面三句话来自[脚本生成的测试集](backend/src/main/resources/ai/eval-test.jsonl)，均为离线样本。对照[模型与 Top-3 首测](backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json)和 [Top-3 复测](backend/tools/eval/reports/eval-rag-k3-seq-rerun-2026-11-26.json)，三笔金额都识别正确，差异集中在分类上。

| 输入 | 测试集标注 | 仅模型 | 加检索 · 首测 | 加检索 · 复测 |
|---|---|---|---|---|
| 今天高德打车51元 | 打车 | 交通出行 | 打车 | 打车 |
| 前天买学习资料68元 | 学习工具 | 书籍 | 学习工具 | 书籍 |
| 买锅碗花了128块 | 家居 | 日用百货 | 日用百货 | 日用百货 |

- **打车只分到了一级。** 看总交通费时数字仍然对，单查打车费就会漏掉这笔。[提示词](backend/src/main/java/com/smartledger/ai/parse/PromptBuilder.java)优先要求二级分类，还会把检索到的示例交给模型参考。[示例库](backend/src/main/resources/ai/rag-bank.jsonl)里有「打车 32」和「出租车，28元，现金付的」。两次加检索都细分正确，报告没有记录逐条召回结果，无法确定是哪条示例起了作用。
- **学习资料的含义不够明确。** 首测命中，复测又回到了书籍。仅凭「学习资料」很难判断买的是书还是文具。下一轮可以把「买教材」和「买文具」放在一起测，单独跟踪这类含糊的输入。
- **锅碗连续分错。** 按[分类字典](backend/src/main/resources/db/data.sql)，家居和日用百货都是有效的支出分类，检查编码合法性无法识别这个错误。下一步可以给示例库补一对「买炒锅」和「买纸巾」，保留原句做盲测，同时检查日用百货有没有被误分到家居。

## 智能账单问答（NL → SQL）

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

### 问答评测

2026 年的两版评测都使用 `deepseek-flash`，在同一批 [32 笔模拟账单](backend/src/main/resources/ai/ask-eval-seed.jsonl)上逐条回答 [60 个问题](backend/src/main/resources/ai/ask-eval.jsonl)。v2 在独立的 MySQL 8.0.39 实例上运行，直接调用后端问答服务，计时包括意图解析、查询和回答，不含小程序网络耗时。

| 版本与报告 | 查询结果命中 | 最终回答命中 | 模板兜底 | 平均延迟 | P95 延迟 |
|---|---:|---:|---:|---:|---:|
| [v1 · 模型生成 SQL，11 月 26 日](backend/tools/eval/reports/ask-eval-2026-11-26.json) | 60/60 | 60/60 | 未记录 | 1807 ms | 2445 ms |
| [v2 · 12 月 29 日首测](backend/tools/eval/reports/ask-v2-baseline-before-2026-12-29.json) | 60/60 | 60/60 | 5/60 | 2135 ms | 2906 ms |
| [v2 · 同日修复金额边界后](backend/tools/eval/reports/ask-v2-baseline-after-2026-12-29.json) | 60/60 | 60/60 | 8/60 | 2084 ms | 2823 ms |

[评测程序](backend/src/main/java/com/smartledger/ai/eval/AskEvalRunner.java)检查结果和回答中是否出现预期数值。例如把「本月餐饮 37 元」答成「上月餐饮 37 元」仍可能通过。**60/60 只表示数值命中**，其中包括模板返回的数字。

v2 复测时，52 道题由模型生成回答，另外 8 道题的回答生成超过 1.5 秒，系统改用查询结果套用模板。两版测试日期不同，不能把耗时差异全部归因于 SQL 编译方式。

### 数字问句专项

原来的 60 道题都没有阿拉伯数字。小程序曾把「12月吃饭花了多少？」当作记账输入。现在[首页分流规则](miniprogram/utils/ask-text.js)先识别问句和查询指令，再拆分多笔记账。「12 月吃饭花了多少」进入查账，「12 月 1 日午饭 30 元」仍进入记账。

前端分流正确后，后端还要区分「超过」和「至少」。[6 道数字题](backend/tools/eval/ask-numeric.jsonl)的[首测](backend/tools/eval/reports/ask-v2-numeric-before-2026-12-29.json)只命中 5 道。问「这个月超过 120 元的支出有几笔」时，编译器用了 `>=`，把刚好 120 元的电费也算了进去，结果从 3 笔变成了 4 笔。

现在意图可以分别指定上下限是否包含临界值，编译器据此选择固定的比较运算符，金额仍通过参数绑定。[复测](backend/tools/eval/reports/ask-v2-numeric-after-2026-12-29.json)查询结果命中 6/6，回答命中 6/6，6 题均由模型生成回答。「超过 120 元」返回 3 笔，「至少 120 元」返回 4 笔。这组题单独计分，未并入 60 题基准。

### 复现步骤

在仓库根目录运行 `node --test tests/ask-text.test.js` 可以单独检查前端分流，无需模型密钥。后端评测会调用外部模型并替换测试账号 `eval_ask_user` 的账单，请先按上文配置独立测试库和 `DEEPSEEK_API_KEY`。仅对可公开的模拟数据开启 `ask-details`，它会在报告中保留逐题回答和结果。

```bash
# 可选：重新生成模拟账单、60 道基准题和 6 道数字题
# python backend/tools/eval/gen_ask_dataset.py
(cd backend && sh ./mvnw package -DskipTests)

# 运行基准集。复测数字题时，将数据集改为 backend/tools/eval/ask-numeric.jsonl 并更换输出文件名。
java -jar backend/target/smart-ledger-backend-1.0.0.jar \
  --spring.profiles.active=dev \
  --spring.main.web-application-type=none \
  --smartledger.scheduling.enabled=false \
  --smartledger.eval.ask-enabled=true \
  --smartledger.eval.ask-dataset=classpath:ai/ask-eval.jsonl \
  --smartledger.eval.ask-details=true \
  --smartledger.eval.ask-output=ask-eval-report.json \
  --smartledger.ai.enabled=true
```

在 `backend/` 下运行 `sh ./mvnw test`（Windows 用 `.\mvnw.cmd test`）可以执行后端测试，目前共 203 个用例。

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
2. 仓库默认连接线上服务。开发者工具本地调试时，将 `miniprogram/config/env.js` 的 `ENV` 改为 `'dev'`，默认地址为 `http://127.0.0.1:8080`。真机联调时临时改用电脑的局域网地址
3. 本地调试勾选「不校验合法域名」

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

`docs/` 下包含需求规格、概要设计、数据库设计、接口设计、测试计划、迭代规划与 UI 交互设计，可作为了解系统设计意图的入口。

## License

[MIT License](LICENSE)
