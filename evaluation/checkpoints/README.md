# M11 按题续审与模型可靠性

[项目首页](../../README.md) · [V9 迁移](../../server/src/main/resources/db/migration/V9__review_checkpoints.sql) · [套件记录](checks.json) · [离线复核脚本](report.cjs)

真实 MySQL、Redis、RocketMQ、MinIO、Qdrant 环境 84 项全部通过，默认 H2 模式 81 项通过、3 项按条件跳过。前端 vue-tsc 与 Vite 构建通过。验收时回归测试和模型实验使用独立数据库实例。

## 审核中断实验

2026-12-17，Windows 11，JDK 21，MySQL 8、Redis、RocketMQ、Qdrant、MinIO，使用[三份 Java 并发资料](../local-model/java/)。[本机模拟服务](interrupt.cjs)固定生成 8 道简答题，按 5+3 拆成两个题批。第 7 个 CRITIC 请求首次返回 HTTP 503，故障跨过了题批边界。此处测量恢复逻辑，不评估模拟模型的答题能力。

| 场景 | 审核阶段执行次数 | 成功审核请求 | 重复成功审核 | 全流程请求 | 成功用量 | 额外预留 | 账本合计 |
|---|---:|---:|---:|---:|---:|---:|---:|
| [M11 无故障](control.json) | 1 | 8 | 0 | 11 | 330 | 0 | 330 |
| [M10 注入 503](baseline.json) | 2 | 14 | 6 | 18 | 510 | 1,843 | 2,353 |
| [M11 注入 503](resumed.json) | 2 | 8 | 0 | 12 | 330 | 1,843 | 2,173 |

- 三组都成功下载 ZIP。对序列化题目列表与质量摘要分别做 SHA-256 比较，两项各自三组一致。未比较 ZIP 二进制，包内包含项目标识。
- 成功用量是模拟服务每次固定回报 20 输入和 10 输出 Token。失败的 503 没有用量，按客户端预留额计入账本。两组故障对比少 6 次请求、180 个模拟 Token。该数字不能外推为真实 API 节省金额。
- 运行 `node evaluation/checkpoints/report.cjs` 离线检查事件、故障位置、重复请求、账本和摘要。模拟服务只在脚本运行时监听 127.0.0.1，脚本会创建测试账号、项目和对象，并将当前结果写入 `.local/onepass/`。离线 report.cjs 读取的是历史记录。

## M29 补题中断回归

在同一模拟环境中执行 `node evaluation/checkpoints/interrupt.cjs repair`。每个题批故意漏掉最后一题，共留下两处缺口。第七次审核（首道补题的审核）首次返回 HTTP 503。脚本检查两次改写、无额外分配调用、审核恢复后无重复成功审核、八个不同证据以及 ZIP 下载。结果写入 `.local/onepass/repair.json`，与上方历史对照数据分开。

## M35 手册回退与重新出题

用同一模拟服务运行 `node evaluation/checkpoints/interrupt.cjs handbook`。在一章中遗漏一段、伪造一个引用、拒绝一段改写，其余逐字引用。脚本逐段比较交付内容与选材原文，检查全程仅发生一次规划、一次章节生成、一次改写审核，并验证 ZIP 可下载。模型返回预设判定，用于验证流程。

运行 `node evaluation/checkpoints/interrupt.cjs rewrite`，让审核模型拒绝第一条证据对应的原题。检查同一条证据上重出一题，八题共九次审核，原题未交付。

## 保存什么，什么时候复用

[ReviewCheckpoints](../../server/src/main/java/dev/studyforge/generation/ReviewCheckpoints.java) · [QualityReview](../../server/src/main/java/dev/studyforge/generation/QualityReview.java) · [ReviewStore](../../server/src/main/java/dev/studyforge/project/ReviewStore.java)

```mermaid
flowchart TD
  A[领取 VALIDATE] --> B[读取本版本草稿并核实原文、偏移和片段哈希]
  B --> C[按固定顺序访问段落与题目]
  C --> D{判定或修复检查点有效吗}
  D -->|否| E[执行判定或修复]
  E --> F[短事务校验项目、版本、令牌、租约和截止时间]
  F --> G[保存可复用的分项结果]
  D -->|是| H[恢复分项结果]
  H --> I[重新执行全局判重、覆盖率统计与缺口修复]
  G --> I
  I --> J[同事务发布审核记录与产物、清理检查点]
```

- `review_checkpoint` 主键为项目、计划版本、项目内条目标识、轮次和操作。条目标识含章节或题批及槽位，操作分 PARAGRAPH、QUESTION 和 REPAIR。只有分项判定和非空修复结果可复用。预算耗尽、无法核实、异常和空值不缓存为有效判定。
- 每次恢复重新核对原文证据，按当前版本加载最近 24 小时的检查点。模型名、端点、提示版本、规则版本、计划、判定输入与来源参与指纹，结果另有摘要。修复输入含原题、替换证据和失败原因。摘要验证失败会重算，不依赖历史“已通过”标签直接发布。
- 过期是读取限制。记录在成功发布或项目软删除时随事务清除，长时间停留在失败状态的项目仍占用存储。修复结果可含题目文本，需按原资料权限保护数据库。摘要用于检测损坏，不防具有数据库写权限的主动篡改。
- 已提交的逐项结果能跨租约复用。若进程在服务商返回后、检查点提交前退出，当前条目仍可能重复调用。审核之外的规划、章节和题批继续使用原有子任务恢复方式。

## 临时故障和质量边界

[AgentClient](../../server/src/main/java/dev/studyforge/generation/AgentClient.java) · [ModelCircuit](../../server/src/main/java/dev/studyforge/generation/ModelCircuit.java) · [EvidenceRules](../../server/src/main/java/dev/studyforge/generation/EvidenceRules.java)

| 情况 | 行为 |
|---|---|
| 请求超时或任务剩余时间较短 | 发请求前取模型超时与剩余时间的较小值。项目已过期时阻止继续预留或提交 |
| 连接失败、请求超时、408、429、5xx | 同一个模型客户端连续 3 次临时错误后暂停 5 秒。期间直接返回 CIRCUIT_OPEN，不新增预算。到期只放行一个探测，临时失败则重新冷却。记录状态切换，旧请求不能覆盖新状态 |
| 401、403 和其他永久请求错误 | 失败并保留错误分类，不尝试用本地规则伪造成功。服务端日志与前端提示不回显密钥或供应商响应正文 |
| 输出截断、JSON 损坏、关键结构不合规 | 对应 TRUNCATED、INVALID_JSON、INVALID_SCHEMA。按任务策略有界重试。批内局部坏题继续交由逐项审核，保留合格项 |
| 数值、单位、条件或否定出现问题 | 确定性规则可否决，未发现问题仍须通过原审核。判断题若正确答案为“不一致”，允许故意构造错误命题，再交给盲答判断 |

熔断状态在单个 JVM 内，重启会清空。它不协调不同进程。时限、手动重试和调用预算继承 [M10](../recovery/README.md)，不会因复用或重试清零。

## 规则和真实模型分开验收

[固定规则样本](../../server/src/test/resources/m11-evidence.tsv)含 24 组，数字、单位、否定和条件各 6 组，12 组允许继续审核、12 组应拦截。首轮 1 组误拦、2 组漏拦，均涉及限定词与数字之间夹有动词。修正后同一组样本误拦 0、漏拦 0。它们属于开发回归集，不能作为未见资料的准确率。还单独检查了即使模型认可也要拒绝错误单位，以及故意为假的判断题不应被提前删除。

规则只覆盖部分中文表达、阿拉伯数字和常用单位。复杂同义改写、跨句条件、中文数字、多个主体或双重否定仍可能误判。相同模型参与生成和审核也会共享偏差。

| 本机 Qwen3-4B-Instruct-2507-Q4_K_M | 耗时 | 请求 | Token | 题目交付 | 手册 / 题库考点 |
|---|---:|---:|---:|---:|---|
| [开发中首次运行](qwen-first.json) | 31.907 秒 | 23 | 10,008 | 8/8 | 8/8、8/8 |
| [最终构建复跑](qwen.json) | 29.973 秒 | 21 | 9,361 | 8/8 | 8/8、8/8 |

两次均未注入故障。对照最终运行的 8 道题及其绑定来源，未发现答案键与原文直接冲突，题型和修复次数存在差异。该复核使用同一组资料，不是独立标注评测。按 [M7](../local-model/README.md) 启动本地适配器和配置模型，设置 SF_UI 指向后端再运行 `node evaluation/local-model/accept.cjs`，用 `node evaluation/checkpoints/report.cjs --capture-qwen` 从本次 .local/java7.json 提取记录。

## 复跑中断实验

先按[项目首页](../../README.md)准备独立测试库、桶、队列和向量前缀。**不同配置的进程不要共用同一数据库。** 一次并行验证中，回归实例和模拟服务实例共用了测试库，导致任务由不同实例领取。复查用量记录证实同一项目出现两个模型。两套 MySQL 实例分离后复测，报告只引用隔离运行的结果。

在仓库根目录用 PowerShell 7 启动测试后端。下方配置只用于本机脚本，模型密钥是模拟服务的占位值。

```powershell
npm install --prefix .local playwright-core@1.66.0
$env:SERVER_PORT='19119'
$env:MODEL_MODE='openai'
$env:MODEL_BASE_URL='http://127.0.0.1:19118/v1'
$env:MODEL_NAME='fixture-v1'
$env:MODEL_API_KEY=[guid]::NewGuid().ToString('N')
$env:TASK_NAMESPACE='StudyForgeM11Experiment'
$env:QDRANT_PREFIX='sf_m11_exp_'
$env:MINIO_BUCKET='sf-m11-exp'
Set-Location server
mvn spring-boot:run
```

另一个终端在根目录依次运行以下命令。

```powershell
node evaluation/checkpoints/interrupt.cjs control
node evaluation/checkpoints/interrupt.cjs resumed
node evaluation/checkpoints/interrupt.cjs repair
node evaluation/checkpoints/interrupt.cjs handbook
node evaluation/checkpoints/interrupt.cjs rewrite
node evaluation/checkpoints/report.cjs
```

历史 baseline 由保留的 M10 构建在迁移前运行。没有旧构建时可在**单独的源码副本**中执行 `git apply evaluation/checkpoints/no-reuse.patch`，仅在实验中强制检查点未命中。停止正常实验实例，使用副本运行同一配置，执行 `node evaluation/checkpoints/interrupt.cjs baseline`。此方式模拟重复审核，不能复原历史实现的所有细节。

后端按首页说明执行 `mvn -ntp -B clean verify`。重点用例见 [检查点](../../server/src/test/java/dev/studyforge/generation/ReviewCheckpointsTest.java)、[模型传输](../../server/src/test/java/dev/studyforge/AgentClientTest.java)、[熔断状态机](../../server/src/test/java/dev/studyforge/generation/ModelCircuitTest.java)、[语义反例](../../server/src/test/java/dev/studyforge/generation/EvidenceRulesTest.java)。进程级崩溃、跨服务中断与负载复验仍在 M13 计划内。
