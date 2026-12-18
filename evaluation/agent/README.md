# StudyForge AI · M14～M17 验收记录

2026-12-17，Windows、JDK 21、单机 Docker。对照组为 M13 后 P0、P1 的本地版本。沿用 15 张表，新增 [V12 迁移](../../server/src/main/resources/db/migration/V12__evidence_rank.sql)。升级已有库请先备份，应用启动时由 Flyway 加列。

## 联合回归

| 环境 | 通过 | 条件跳过 | 失败与错误 | 行覆盖率 | 分支覆盖率 |
|---|---:|---:|---:|---:|---:|
| [H2、内存对象存储、进程内投递](h2.json) | 108 | 5 | 0 | 83.12% | 70.63% |
| [独立 MySQL 空库、Redis、RocketMQ、MinIO、Qdrant](integration.json) | 113 | 0 | 0 | 91.32% | 75.79% |

同一套后端测试运行两次，数字不累加。JSON 由 Surefire 套件结果和 JaCoCo 报告提取。两次 Maven clean verify 均通过 Spotless、ArchUnit 和覆盖率门禁。前端执行 npm test 和 npm run build，4 项组件测试及类型检查、构建均通过。后端回归默认使用模型桩，真实模型单独验证。见[项目运行说明](../../README.md)。

## M14 进度推送

[事务通知](../../server/src/main/java/dev/studyforge/task/ProgressRelay.java)只广播实例标识和项目 ID，按 TASK_NAMESPACE 隔离。Redis 不可用时保留本机通知，每 10 秒按活跃项目对账。首次订阅先鉴权，登记后补读，覆盖登记前后状态变化。[推送器](../../server/src/main/java/dev/studyforge/task/ProgressStreams.java)按项目串行读取最新快照，每个客户端独立写出，最多一个待发快照。旧版本不会覆盖较新版本。

[并发测试](../../server/src/test/java/dev/studyforge/task/ProgressStreamsTest.java)用两个订阅者验证一次刷新只增加一次快照查询。阻塞其中一个订阅者时，另一个先完成。慢订阅者恢复后跳过积压的中间态并收到终态。测试还用真实 Redis 连接两个独立的广播组件，验证跨组件通知与自身消息过滤。[事务测试](../../server/src/test/java/dev/studyforge/task/TasksTest.java)验证回滚不推送。以上未模拟千级真实浏览器连接，也未验证双 JVM 下的会话共享。

## M15 归并评测

[旧样本 14 对](../retrieval/pairs.tsv)与[新增样本 20 对](../merge/pairs.tsv)均在改动前后运行同一套[规则测试](../../server/src/test/java/dev/studyforge/knowledge/MergeCorpusTest.java)。[计数原文](results.txt)中 tp、fp、fn 分别指正确合并、误合并和漏合并。仅将 EQUIVALENT 作为正类，冲突单独统计。

| 规则版本 | 正确合并 | 误合并 | 漏合并 | 精确率 | 召回率 | F1 | 冲突检出 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 加固后基线 | 4 | 0 | 7 | 100% | 36.4% | 0.533 | 5/8 |
| M15 | 10 | 0 | 1 | 100% | 90.9% | 0.952 | 8/8 |

首轮发现的六个边界样本已通过。仍漏掉旧样本中的“写入后立即移除缓存”和“更新数据后立刻清除缓存”。这组样本参与了规则开发，不能据此推算新领域准确率。此表不含任何模型裁判结果。

[语义归并](../../server/src/main/java/dev/studyforge/knowledge/SemanticMerge.java)通过 MODEL_MODE=openai 与 SEMANTIC_MERGE=true 启用。启用后在分析阶段就可能向配置的模型发送短原句。单次归并最多请求模型一次。项目用量中已有 MERGE 记录时跳过重复调用，预算不足、主体或适用范围不同、候选未达阈值时跳过。只核验同显式概念、同版本且通过保护规则的跨文件候选。复杂跨概念改写仍可能漏判。异常返回保留规则结果，取消和截止信号继续传播。

## M16 证据选材

[实现](../../server/src/main/java/dev/studyforge/generation/EvidenceSelector.java)将上下文命中的片段顺序与降级标志保存在 project.evidence_rank_json。并发首批可同时检索，项目行锁决定采用哪一份结果，未持有有效生成租约的任务不能写入。缓存不保存原句。按大纲修订号和章节索引复用，重新生成单个批次时沿用既定范围。首次若发生降级，该章保持当时的排序，避免恢复向量服务后批次错位。

[生成器测试](../../server/src/test/java/dev/studyforge/generation/ReviewCheckpointsTest.java)将一条争议证据和一条跨章节证据排在相关证据前面，断言手册及题库首选符合条件的第 6 个概念。两批合计 6 个证据不重复，后续取材不再检索，失效租约写入被拒绝。这个测试控制了检索排名，验证排序如何影响生成器输入，没有测量大规模检索精度。

## M17 局部重规划

[局部规划器](../../server/src/main/java/dev/studyforge/generation/ChapterReplanner.java)只分配本章可用证据。失败原因、原证据和未覆盖概念进入规划请求。通过的题位不参与分配，重复编号、越界证据或缺项触发整份方案回退。每章每轮最多 8 个待修复题位与 12 个候选，仍受两轮修复、项目预算和时间上限约束。重试按输入摘要复用计划，修复后仍由 Critic 审核。报告记录规划方式和分配数量。

[审核回归](../../server/src/test/java/dev/studyforge/generation/ReviewCheckpointsTest.java)覆盖预算不足、超时、非法方案、同输入续审。[HTTP 流程](../../server/src/test/java/dev/studyforge/ProjectFlowTest.java)注入虚构引用和错误答案，核对报告、修复数量和最终交付。

## 可选真实模型验证

按 [M7 的本地模型准备步骤](../local-model/README.md)安装依赖和权重。停止占用回环地址 19107 端口的旧适配器后，从项目根目录运行 `node evaluation/agent/loopback.mjs`。脚本只在进程内生成临时密钥，单独运行 [LocalModelProbe](../../server/src/test/java/dev/studyforge/generation/LocalModelProbe.java)，不计入常规 113 项。这里使用真实 BGE 和 Qwen3-4B-Instruct-2507-Q4_K_M，预算与任务对象使用替身。

- 两条关于连接池复用数据库连接的陈述经规则处理仍为两条，经模型判定归并为一条，两个来源均保留。
- 为重复题位重新分配证据，模型从两个选项中选出 E2，服务端校验通过。

仅验证这两个固定输入的模型调用与输出约束。按 M9 脚本的非空行口径统计，服务端主目录 8,489 行，服务端测试 3,564 行，前端 src 1,602 行，合计 13,655 行。未运行外部付费模型，未重复执行 M13 全部故障压测和浏览器端到端演练，未推送 GitHub。
