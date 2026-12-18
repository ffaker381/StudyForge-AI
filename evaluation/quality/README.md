# StudyForge AI · M18～M23 验收记录

2026-12-17，Windows、JDK 21、单机 Docker。与 [M17](../agent/README.md) 相比，不增加表、迁移或外部服务。后端在 server 目录执行 `mvn clean verify`，前端在 client 目录执行 `npm test` 和 `npm run build`。环境变量见[运行说明](../../README.md)。

## 回归结果

| 环境 | 通过 | 条件跳过 | 失败与错误 | 行覆盖率 | 分支覆盖率 |
|---|---:|---:|---:|---:|---:|
| [H2 和本地投递](h2.json) | 119 | 5 | 0 | 83.66% | 71.49% |
| [MySQL 空库、Redis、RocketMQ、MinIO、Qdrant](integration.json) | 124 | 0 | 0 | 91.38% | 76.44% |

前端 4 项测试通过，vue-tsc 类型检查和 Vite 生产构建通过。两套后端环境执行同一套测试，数量不累加。常规回归使用模型桩。下列评测只覆盖所述条件。

## M18 事实校验

在修改生产代码前先执行新增用例，5 项中 4 项失败。旧实现同时接受相反的权限声明、放行无依据的重试次数、漏配一个题位、让未命中片段挤掉第二名。对应回归见[归并语料测试](../../server/src/test/java/dev/studyforge/knowledge/MergeCorpusTest.java)和[生成测试](../../server/src/test/java/dev/studyforge/generation/OptimizationTest.java)。

[比较规则](../../server/src/main/java/dev/studyforge/knowledge/FactRules.java)复用于知识归并和证据审核。原句及引用位置保持不变。审核拦截凭空添加的数量、部分条件丢失与权限反转。不会将规则通过视为独立作答通过。

| 语料 | 正确合并 / 应合并 | 误合并 | 检出冲突 / 应检出 |
|---|---:|---:|---:|
| [M6](../retrieval/pairs.tsv) 与 [M15](../merge/pairs.tsv)，34 对 | 10/11 | 0 | 8/8 |
| [M23 开发样本](pairs.tsv)，15 对，初次 | 4/5 | 0 | 3/4 |
| M23 开发样本，补充语序和权限规则后 | 5/5 | 0 | 4/4 |
| [留出样本](unseen.tsv)，另 15 对 | 4/5 | 0 | 3/4 |

仅把 EQUIVALENT 作为正类，两边都标记 DISPUTED 才算发现冲突。留出样本为本地手工构造，未根据结果再次调规则，误合并和误报冲突会令测试失败，漏判另行列出。漏合并“证书将在签发后生效”和“签发后证书生效”，漏判“年卡包含免费寄存”和“年卡不包含免费寄存”。旧语料中写入后清除缓存的改写仍未合并。样本很小，不能外推真实文档的准确率。

## M19～M20 题位分配与证据排序

- [补位器](../../server/src/main/java/dev/studyforge/generation/RepairMatcher.java)按上一轮实际使用的证据构图。A 可用 E1、E2，B 只能用 E1 时，两个输入顺序都得到 A 用 E2、B 用 E1。枚举四个题位、三个候选的 256 种前次引用组合，逐个与穷举最大数量比较。最优范围限于给定候选和当前轮，不能保证最终题目均通过。
- [审核流程](../../server/src/main/java/dev/studyforge/generation/QualityReview.java)保护已通过及本轮预留的原文。多答案等题目缺陷允许在没有替代项时继续沿用可靠原句。端到端回归覆盖连续两轮仍失败时记录三次审核且不发布空包。
- [选材器](../../server/src/main/java/dev/studyforge/generation/EvidenceSelector.java)每三个排名分成一组，未命中项排最后。同文件前两名优先于其他文件的未命中项，同组有第三名命中时可优先展示另一文件。该回归验证固定排名下的选择行为，没有测量真实检索召回率提升。

## M21～M22 故障处理和资源隔离

[分类器](../../server/src/main/java/dev/studyforge/FailurePolicy.java)集中处理接口和任务的常规异常，模型和预算仍保留专用错误码。未知故障停止自动重试，按追踪编号、异常类型和应用代码位置定位。测试验证了 SQL 错误、数据约束、连接、锁冲突及 HTTP 状态。依赖如果将配置错误一律包装成 503，仍可能触发有限重试。

[隔离测试](../../server/src/test/java/dev/studyforge/task/SchedulerIsolationTest.java)阻塞归并线程并填满 16 个排队位置，额外任务走背压路径，解析任务仍可被领取。[并发测试](../../server/src/test/java/dev/studyforge/generation/ModelCapacityTest.java)用单许可阻塞预算预留，验证争用、截止和中断不会多扣预算，异常后下个请求能重新获得许可。并发上限按实例生效。

首轮 MySQL 联测遇到一次生成任务提交时获取锁失败。原路径重新领取任务并再次调用生成器。已将章节和题批的数据库提交单独保护。仅在 Spring 抛出 CannotAcquireLockException 并回滚事务后，使用同一份内存结果再次调用事务方法，重新校验项目、版本、状态、期限和租约。第二次仍遇锁冲突再进入原任务重试流程。连接丢失导致提交结果未知时不走这个快速重提路径。进程重启或持续冲突仍可能发生额外模型调用。

同一个[隔离测试类](../../server/src/test/java/dev/studyforge/task/SchedulerIsolationTest.java)注入提交成功、租约撤销、连续锁冲突及未知错误，分别断言只准备一次、无权发布时丢弃、重试有界和未知错误不自动重试。实际锁冲突的出现依赖并发时序。

## M23 检索与目标审核

[目标拆解](../../server/src/main/java/dev/studyforge/generation/GoalReview.java)按常见分隔符提取最多 8 个短语，每个短语 2～48 字符。多个目标时按与章节标题和重点的字面匹配优先选择两个补充查询。每路去重后按 1/(60 + 名次) 求和，保留前 32 个片段编号。部分失败保留其他结果并标记降级。并发首次选材仍可能重复检索，只有一份排序快照生效。

[验证用例](../../server/src/test/java/dev/studyforge/generation/GoalReviewTest.java)覆盖三路中一路失败、旧报告可读、干扰项不计命中、引用与成品需共同命中。报告输出首个匹配的证据编号。目标核对不判断语义充分性，不触发额外模型调用或自动改变交付状态。

## 运行指标和规模

[原始计数](results.txt)包括两次规则评测与临时 Micrometer 注册表导出的 Prometheus 文本。按枚举各写入一次，未知拒绝原因落入 OTHER，验证导出名称及标签边界。示例值不代表生产流量。以下为当时的监控标签，M29 起已移除分配指标。REPLAN_LOCAL 是规则分配，REPLAN_FALLBACK 包括无效方案、模型异常和预算保护。GOAL_UNCONFIRMED 只表示没有共同字面命中。

从项目根目录运行 `node scripts/check-repository.cjs`。69 个 Java 主源码文件，15 张表。按非空行统计，server/src/main 为 8,862 行，server/src/test 为 3,953 行，client/src 为 1,603 行，合计 14,418 行。比 M17 增加 763 行，其中 389 行是后端测试。该口径不含评测脚本、报告、生成物与本地权重。

## 可选模型验证

以下为 M29 之前的历史记录。当前 `node evaluation/agent/loopback.mjs` 仅运行语义归并探针。本机 BGE 提供候选向量，Qwen3-4B-Instruct-2507-Q4_K_M 完成一组 MERGE 与一组 REPLAN。两条同义原句合并后仍保留两个来源，题位避开 E1 并分配 E2。使用临时回环密钥、固定样本和模拟预算。本次验证未运行外部付费模型、M13 整套压测、浏览器端到端或 GitHub 托管 CI。
