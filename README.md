# 萌萌记账 · smart-ledger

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
├── docs/                          运行截图、需求、设计、接口与测试文档
└── Accounting system/
    ├── backend/                   Spring Boot 后端
    │   ├── src/main/java/com/smartledger/
    │   │   ├── controller/        16 个 REST 控制器
    │   │   ├── service/           业务逻辑
    │   │   ├── ai/                文本/视觉解析、Prompt 构建、结果校验
    │   │   ├── ai/ask/            智能问答：Prompt、只读 SQL 守卫、参数化执行
    │   │   ├── ai/rag/            向量检索：示例库加载、余弦召回、失败降级
    │   │   ├── ai/eval/           离线评测器（解析三组对照 + 问答评测）
    │   │   ├── mapper/            MyBatis-Plus 数据访问
    │   │   ├── entity/ dto/       实体与传输对象
    │   │   ├── config/            拦截器、缓存、静态资源映射
    │   │   └── common/            统一响应、异常处理、工具类
    │   ├── src/test/              单元测试（SQL 守卫、问答编排、答案比对、统计口径）
    │   ├── tools/eval/            评测集生成脚本与历史报告
    │   └── src/main/resources/
    │       ├── ai/                检索示例库与评测集（JSONL）
    │       ├── db/schema.sql      建表脚本（可重复执行）
    │       ├── db/data.sql        字典数据（分类、支付渠道）
    │       └── application*.yml   多环境配置
    ├── miniprogram/               微信小程序
    │   ├── pages/                 15 个页面（首页、日历、统计、我的、登录等）
    │   ├── components/            自定义组件（账单表单、分类选择器、空态、抽屉等）
    │   ├── utils/                 请求封装、登录鉴权、存储、格式化
    │   └── config/env.js          环境与接口地址配置
    └── deploy/                    部署套件
        ├── nginx/                 站点配置（HTTPS + 反向代理）
        ├── systemd/               服务单元文件
        ├── env/                   环境变量模板
        └── server-setup.sh        服务器初始化脚本
```

## AI 解析与评测

文本记账有三种解析方式，可以通过环境变量切换。

| 模式 | 说明 |
|---|---|
| 本地规则 | 用关键词和正则表达式解析，不调用模型 |
| 大模型 | DeepSeek 返回结构化数据，后端校验金额、日期和分类等字段 |
| 大模型 + RAG | 先用 `text-embedding-v4` 从示例库里找出相似的记账记录，再交给模型参考，默认最多取 3 条 |

为了看看检索对分类有没有帮助，我用[脚本](Accounting%20system/backend/tools/eval/gen_eval_dataset.py)为 54 个二级分类各生成了 4 条记账短句。每类 2 条放进[示例库](Accounting%20system/backend/src/main/resources/ai/rag-bank.jsonl)，另 2 条换个说法用来[测试](Accounting%20system/backend/src/main/resources/ai/eval-test.jsonl)。所以每组实际测试的是 **108 条**。

下面是 2026 年 11 月 26 日的离线评测结果。各组都用同一批短句，模型组使用 `deepseek-flash`。这些数字只反映这批样本上的表现。

| 解析方式 | 金额正确 | 分类正确（Top-1） | 平均耗时 | P95 耗时 | 平均输入 Token |
|---|---:|---:|---:|---:|---:|
| [本地规则](Accounting%20system/backend/tools/eval/reports/eval-2026-11-26.json) | 108/108 | 63/108（58.33%） | 3 ms | 1 ms | 0 |
| [大模型](Accounting%20system/backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 88/108（81.48%） | 1351 ms | 2493 ms | 480 |
| [大模型 + RAG（Top-5）](Accounting%20system/backend/tools/eval/reports/eval-rag-k5-seq-2026-11-26.json) | 108/108 | 99/108（91.67%） | 1968 ms | 5067 ms | 657 |
| [大模型 + RAG（Top-3）](Accounting%20system/backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 102/108（94.44%） | 1891 ms | 4393 ms | 596 |
| [Top-3 复测](Accounting%20system/backend/tools/eval/reports/eval-rag-k3-seq-rerun-2026-11-26.json) | 108/108 | 99/108（91.67%） | 2004 ms | 4496 ms | 596 |

本地规则的数据来自第一轮测试，模型组的数据来自之后的顺序测试。表中模型组的耗时只包括模型调用和结果校验，检索时间单独统计。点击表中各组名称可以查看原始报告。

如果想自己跑一遍，先准备一个独立的测试库，配置好 `SPRING_DATASOURCE_URL`、`DB_USERNAME`、`DB_PASSWORD` 和模型密钥。两组评测都会调用外部模型，请勿连接生产库。以下命令都在仓库的 `Accounting system/` 目录下执行。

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

## 智能账单问答（NL → SQL）

向 `POST /api/ai/ask` 发送 `{"question": "这个月吃饭花了多少"}`，接口会返回中文回答、执行的 SQL、查询结果和耗时。

模型先把问题转成 SQL，后端校验后执行查询，再把结果交给模型组织成中文回答。

- `SqlGuard` 检查 SQL 是否为单条只读查询，限制查询表为 `bill`，并检查用户和逻辑删除条件
- 执行时由服务端绑定当前用户的 `openid`，使用只读事务，查询超时 3 秒，最多返回 200 行
- 如果模型没能生成回答，就用查询结果直接拼出答复

[2026 年 11 月 26 日的问答评测](Accounting%20system/backend/tools/eval/reports/ask-eval-2026-11-26.json)使用 32 笔预设账单，测试了 60 个问题。

| 指标 | 结果 |
|---|---|
| 查询结果中包含预期数值 | 60/60 |
| 中文回答中包含预期数值 | 60/60 |
| 平均延迟 | 1807 ms |
| P95 延迟 | 2445 ms |

[评测程序](Accounting%20system/backend/src/main/java/com/smartledger/ai/eval/AskEvalRunner.java)只检查预期数值有没有出现。比如预期是「本月餐饮 37 元」，即使回答成「上月餐饮 37 元」也可能通过，因此 60/60 只代表数值命中，不能说明每句话都答对了。

运行问答评测时，程序会先清空测试账号 `eval_ask_user` 的旧账单，再写入预设账单。请使用上面准备的独立测试库。

```bash
# 如需重新生成种子账单和问句，可先运行下面这条命令
# python backend/tools/eval/gen_ask_dataset.py
(cd backend && sh ./mvnw package -DskipTests)

java -jar backend/target/smart-ledger-backend-1.0.0.jar \
  --spring.profiles.active=dev \
  --spring.main.web-application-type=none \
  --smartledger.eval.ask-enabled=true \
  --smartledger.eval.ask-output=ask-eval-report.json \
  --smartledger.ai.enabled=true
```

在 `backend/` 下运行 `sh ./mvnw test`（Windows 用 `.\mvnw.cmd test`）可以执行后端测试，目前共 24 个用例。

## 快速开始

先在仓库根目录执行 `cd "Accounting system"`。下文的 `backend/`、`miniprogram/` 和 `deploy/` 都在这个目录下。

### 1. 初始化数据库

```bash
mysql -uroot -p -e "CREATE DATABASE smart_ledger DEFAULT CHARSET utf8mb4 COLLATE utf8mb4_general_ci;"
mysql --default-character-set=utf8mb4 -uroot -p smart_ledger < "backend/src/main/resources/db/schema.sql"
mysql --default-character-set=utf8mb4 -uroot -p smart_ledger < "backend/src/main/resources/db/data.sql"
```

导入后 `category` 应有 68 条（14 个一级 + 54 个二级），`pay_channel` 5 条。

### 2. 启动后端

本地开发默认加载 `dev` 和 `local` 配置。可以通过环境变量 `DB_USERNAME` 和 `DB_PASSWORD` 设置数据库账号和密码。需要覆盖默认配置时，在 `backend/` 下创建 `application-local.yml`，并从 `backend/` 目录启动服务。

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
2. 仓库默认连接线上服务。本地调试时，将 `miniprogram/config/env.js` 的 `ENV` 改为 `'dev'`，并将 `BASE_URL_MAP.dev` 改为 `'http://127.0.0.1:8080'`
3. 本地调试勾选「不校验合法域名」

## 环境变量

生产环境（`prod`）通过环境变量配置，详见[配置模板](Accounting%20system/deploy/env/smart-ledger.env.example)。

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
# 1. 在 Accounting system 目录下打包，将 jar 上传到服务器的 /opt/smart-ledger/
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
- `application-local.yml`、`application-prod.yml`、证书私钥、`project.private.config.json` 和 `uploads/` 不提交到仓库
- 生产部署时，建议让后端 8080 端口只监听本机，通过 Nginx 对外提供 HTTPS 服务

## 文档

`docs/` 下包含需求规格、概要设计、数据库设计、接口设计、测试计划、迭代规划与 UI 交互设计，可作为了解系统设计意图的入口。

## License

[MIT License](LICENSE)
