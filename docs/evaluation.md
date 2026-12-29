# 记账分类与账单问答评测

[返回首页](../README.md) · [问答流程](../README.md#账单问答)

所有命令从仓库根目录运行。

## AI 解析与评测

文本记账有三种解析方式，可以通过环境变量切换。

| 模式 | 说明 |
|---|---|
| 本地规则 | 用关键词和正则表达式解析，不调用模型 |
| 大模型 | DeepSeek 返回结构化数据，后端校验金额、日期和分类等字段 |
| 大模型 + RAG | 先用 `text-embedding-v4` 从示例库里找出相似的记账记录，再交给模型参考，默认最多取 3 条 |

为了看看检索对分类有没有帮助，我用[脚本](../backend/tools/eval/gen_eval_dataset.py)为 54 个二级分类各生成了 4 条记账短句。每类 2 条放进[示例库](../backend/src/main/resources/ai/rag-bank.jsonl)，另 2 条换个说法用来[测试](../backend/src/main/resources/ai/eval-test.jsonl)。所以每组实际测试的是 **108 条**。

下面是 2026 年 11 月 26 日的离线评测结果。各组都用同一批短句，模型组使用 `deepseek-flash`。这些数字只反映这批样本上的表现。

| 解析方式 | 金额正确 | 分类正确（Top-1） | 平均耗时 | P95 耗时 | 平均输入 Token |
|---|---:|---:|---:|---:|---:|
| [本地规则](../backend/tools/eval/reports/eval-2026-11-26.json) | 108/108 | 63/108（58.33%） | 3 ms | 1 ms | 0 |
| [大模型](../backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 88/108（81.48%） | 1351 ms | 2493 ms | 480 |
| [大模型 + RAG（Top-5）](../backend/tools/eval/reports/eval-rag-k5-seq-2026-11-26.json) | 108/108 | 99/108（91.67%） | 1968 ms | 5067 ms | 657 |
| [大模型 + RAG（Top-3）](../backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json) | 108/108 | 102/108（94.44%） | 1891 ms | 4393 ms | 596 |
| [Top-3 复测](../backend/tools/eval/reports/eval-rag-k3-seq-rerun-2026-11-26.json) | 108/108 | 99/108（91.67%） | 2004 ms | 4496 ms | 596 |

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

下面三句话来自[脚本生成的测试集](../backend/src/main/resources/ai/eval-test.jsonl)，均为离线样本。对照[模型与 Top-3 首测](../backend/tools/eval/reports/eval-ai-rag-k3-seq-2026-11-26.json)和 [Top-3 复测](../backend/tools/eval/reports/eval-rag-k3-seq-rerun-2026-11-26.json)，三笔金额都识别正确，差异集中在分类上。

| 输入 | 测试集标注 | 仅模型 | 加检索 · 首测 | 加检索 · 复测 |
|---|---|---|---|---|
| 今天高德打车51元 | 打车 | 交通出行 | 打车 | 打车 |
| 前天买学习资料68元 | 学习工具 | 书籍 | 学习工具 | 书籍 |
| 买锅碗花了128块 | 家居 | 日用百货 | 日用百货 | 日用百货 |

- **打车只分到了一级。** 看总交通费时数字仍然对，单查打车费就会漏掉这笔。[提示词](../backend/src/main/java/com/smartledger/ai/parse/PromptBuilder.java)优先要求二级分类，还会把检索到的示例交给模型参考。[示例库](../backend/src/main/resources/ai/rag-bank.jsonl)里有「打车 32」和「出租车，28元，现金付的」。两次加检索都细分正确，报告没有记录逐条召回结果，无法确定是哪条示例起了作用。
- **学习资料的含义不够明确。** 首测命中，复测又回到了书籍。仅凭「学习资料」很难判断买的是书还是文具。下一轮可以把「买教材」和「买文具」放在一起测，单独跟踪这类含糊的输入。
- **锅碗连续分错。** 按[分类字典](../backend/src/main/resources/db/data.sql)，家居和日用百货都是有效的支出分类，检查编码合法性无法识别这个错误。下一步可以给示例库补一对「买炒锅」和「买纸巾」，保留原句做盲测，同时检查日用百货有没有被误分到家居。

## 问答评测

2026 年的两版评测都使用 `deepseek-flash`，在同一批 [32 笔模拟账单](../backend/src/main/resources/ai/ask-eval-seed.jsonl)上逐条回答 [60 个问题](../backend/src/main/resources/ai/ask-eval.jsonl)。v2 在独立的 MySQL 8.0.39 实例上运行，直接调用后端问答服务，计时包括意图解析、查询和回答，不含小程序网络耗时。

| 版本与报告 | 查询结果命中 | 最终回答命中 | 模板兜底 | 平均延迟 | P95 延迟 |
|---|---:|---:|---:|---:|---:|
| [v1 · 模型生成 SQL，11 月 26 日](../backend/tools/eval/reports/ask-eval-2026-11-26.json) | 60/60 | 60/60 | 未记录 | 1807 ms | 2445 ms |
| [v2 · 12 月 29 日首测](../backend/tools/eval/reports/ask-v2-baseline-before-2026-12-29.json) | 60/60 | 60/60 | 5/60 | 2135 ms | 2906 ms |
| [v2 · 同日修复金额边界后](../backend/tools/eval/reports/ask-v2-baseline-after-2026-12-29.json) | 60/60 | 60/60 | 8/60 | 2084 ms | 2823 ms |

[评测程序](../backend/src/main/java/com/smartledger/ai/eval/AskEvalRunner.java)检查结果和回答中是否出现预期数值。例如把「本月餐饮 37 元」答成「上月餐饮 37 元」仍可能通过。**60/60 只表示数值命中**，其中包括模板返回的数字。

v2 复测时，52 道题由模型生成回答，另外 8 道题的回答生成超过 1.5 秒，系统改用查询结果套用模板。两版测试日期不同，不能把耗时差异全部归因于 SQL 编译方式。

### 数字问句专项

原来的 60 道题都没有阿拉伯数字。小程序曾把「12月吃饭花了多少？」当作记账输入。现在[首页分流规则](../miniprogram/utils/ask-text.js)先识别问句和查询指令，再拆分多笔记账。「12 月吃饭花了多少」进入查账，「12 月 1 日午饭 30 元」仍进入记账。

前端分流正确后，后端还要区分「超过」和「至少」。[6 道数字题](../backend/tools/eval/ask-numeric.jsonl)的[首测](../backend/tools/eval/reports/ask-v2-numeric-before-2026-12-29.json)只命中 5 道。问「这个月超过 120 元的支出有几笔」时，编译器用了 `>=`，把刚好 120 元的电费也算了进去，结果从 3 笔变成了 4 笔。

现在意图可以分别指定上下限是否包含临界值，编译器据此选择固定的比较运算符，金额仍通过参数绑定。[复测](../backend/tools/eval/reports/ask-v2-numeric-after-2026-12-29.json)查询结果命中 6/6，回答命中 6/6，6 题均由模型生成回答。「超过 120 元」返回 3 笔，「至少 120 元」返回 4 笔。这组题单独计分，未并入 60 题基准。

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
