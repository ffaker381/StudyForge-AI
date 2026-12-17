# StudyForge AI

将多份学习资料整理为带出处的手册与离线练习题库。当前开发版本为 **M23**。归并后先编辑学习大纲，确认后按章节和题批并行生成。默认使用本地规则与 BGE 中文嵌入模型，无需外部密钥。可单独启用兼容 OpenAI Chat Completions 的远程规划、生成与审核服务。

[启动与配置](#start) · [M18～M23 验收](evaluation/m23/README.md) · [M14～M17 验收](evaluation/m17/README.md) · [告警接入](evaluation/hardening/README.md) · [系统架构、ER 与时序图](evaluation/m13/architecture.md) · [M13 故障演练与压测](evaluation/m13/README.md) · [排障手册](evaluation/m13/operations.md)

**M23 本地验收**　15 张表、69 个 Java 主源码文件。真实中间件 124 项后端测试全部通过，行覆盖率 91.38%，分支覆盖率 76.44%。H2 119 项通过、5 项按环境跳过。前端 4 项组件测试、类型检查和生产构建通过。可选语义归并默认关闭，见下文配置。

**P0、P1 历史验收**　真实中间件环境通过 101 项后端测试，前端 4 项组件测试通过。覆盖率、持续集成与故障处理详见[工程加固记录](evaluation/hardening/README.md)。

**M13 历史演练**　单机 10 个故障或竞争场景及 1 个对照均完成交付。36 个项目的 144 个对象通过大小与 SHA-256 核验。可离线执行 `node evaluation/m13/report.cjs` 复核。服务启动问题见[常见问题](#help)。

[M12 请求追踪与监控](evaluation/m12/README.md) · [M11 断点续审与模型故障实验](evaluation/m11/README.md) · [M10 超时、重试与对象清理](evaluation/m10/README.md) · [M9 审查与回归](evaluation/m9/review.md)

**快速预览**　下载下方示例 ZIP，解压后在浏览器打开 `quiz.html`。在 [Java 面试资料](evaluation/m7/java/) 上试用时，可将目标设为“按线程池与异步协作分成两章”，配置 1,200 字、8 道题。默认规则模式适合体验流程，真实模型的题面和审核结果会随调用变化。

[M8 界面对照与演示](evaluation/m8/README.md) · [新版离线学习包](evaluation/sample/StudyForge-M8.zip) · [题库打印稿](evaluation/sample/StudyForge-M8-quiz.pdf) · [部分交付示例](evaluation/sample/StudyForge-M8-partial.zip)

[M7 本机千问接入与评测](evaluation/m7/README.md) · [Java 并发八题成品](evaluation/sample/StudyForge-M7.zip) · [三份面试资料](evaluation/m7/java/)

[M6 发布验收与已知限制](evaluation/m6/README.md) · [两章十题成品](evaluation/sample/StudyForge-M6.zip) · [冲突与部分交付](evaluation/sample/StudyForge-M6-partial.zip) · [手册打印稿](evaluation/sample/StudyForge-M6-handbook.pdf)

## 第一次体验

本标签页会暂存未提交的大纲，刷新后可恢复，换设备前请先保存到服务器。多章题库可按知识点重新分配题量，确认后查看任务进度。工作台按当前版本显示实际题量。新导出的离线题库支持按章节筛选、跳题和查看掌握情况。

1. 注册或登录，创建项目，勾选手册和题库，题量填 3，保存后打开项目卡片。
2. 多选或拖入 [星桥队列样本](evaluation/fixtures/) 的前两份文件，点击“解析资料”。草稿状态、解析失败或取消解析后可移除资料。解析成功后文件锁定。
3. 在“知识归并”中查看陈述及来源，输入问题检索原文。可以修改章节标题、重点、知识点、字数与题量，点击“保存大纲”留待下次使用。准备就绪后点击“确认并生成学习包”。进入手册或题库，点击 E1 等引用，核对来源位置和原文。
4. 展开“生成详情”查看本版本耗时、子任务和重试次数。查看“质量审核”和“报告”。如果只想重做其中一章或一批题，展开“局部重生成”，选择范围并确认。新版本通过审核后可以下载。
5. 切换到手册、题库或报告，点击对应的打印按钮，可在浏览器中另存为 A4 PDF。打印题库将参考答案另起一页。点击“下载 ZIP”，解压后断网打开 `quiz.html`。可以做题、查看答案、收藏和随机练习。离线记录按项目、版本和内容隔离。刷新后回到上次的题目。浏览器禁用本地存储时进度仅保存至本次页面关闭或刷新，移动文件或更换浏览器也可能导致本地记录不可见。

也可以直接下载 [两章十题审核示例包](evaluation/sample/StudyForge-M6.zip)、[冲突与部分交付示例包](evaluation/sample/StudyForge-M6-partial.zip) 或 [单文档三题示例包](evaluation/sample/StudyForge-demo.zip)。手册与题库按项目勾选导出，`report.md` 始终包含。原始资料不打进 ZIP。

**处理边界**　每项目默认最多 10 份文件（DOCUMENT_LIMIT），每份上限 30 MB，支持文本型 PDF（最多 1000 页）和 UTF-8 的 MD、TXT。扫描件、加密文件和无可读正文的文件会提示重新选择。默认最多解析 60 万字符、5000 个原文片段。PDF 保留物理页码，MD 保留标题路径，文本段落用空行分隔，位置从 1 开始。

**生成策略**　在本地模式下，每章优先收录符合重点或检索命中的可用陈述，最多摘录 200 条。数字生成单选题，定义与条件可生成简答，其他句子可用于判断和回忆练习。每条可用摘录最多一道题。目标字数是软约束，资料不足时返回 PARTIAL_SUCCESS 并说明缺题数。学习目标用于检索与版本范围判定。解析与生成均在后台执行。可以关闭弹窗或刷新页面，从工作台重新打开进度。处理中点击“取消任务”后可以继续，失败时可重试当前步骤。仅选题库且没有可用试题时会进入 FAILED。

## 编辑与确认大纲

1. 新建项目，选择手册和题库，填写目标与总量。上传 [缓存与消息队列示例](evaluation/m4/) 的两份文件。每个章节可以调整名称、重点、顺序、字数与题量。点击章节中的知识点列表，先取消原章节中的勾选，再分配到目标章节。未分配的知识点会在底部列出。
2. 每份计划有 1 到 20 章。每章至少绑定一个有已接受陈述的知识点。一个知识点只分配给一个章节，减少跨章重复出题。可修改表单最初的总量，字数总计最多 10 万，题量最多 100。手册模式下每章需要正字数，只生成题库时每章需要正题量。
3. 保存只更新草稿并递增 revision。确认时页面先保存当前编辑，再携带 revision 提交。确认前不会写入正文或题目。过期修改返回 409，确认后计划版本固定为 1。再次确认相同修订只返回已有进度。升级前已处于待确认阶段的旧项目仍按原流程生成。
4. Java 控制阶段、工具可见范围与结果提交。Planner 获取目标、概念目录和争议说明，返回结构化章节。Executor 每次只接收本章或本批证据。每章手册一个任务，题目每 5 道一批，按已接受陈述的稳定顺序分配考点与题型。各批直接取原文证据，全部成功后汇合校验，再按大纲顺序导出。已有成果保存在 artifact。

### 审核与局部修复

- 每个段落和题目都要能回查到本项目中已接受的陈述。服务端核对本批证据、原文范围、摘录和 SHA-256。争议陈述不进入出题池。报告分别统计手册、题库对大纲中目标知识点的覆盖，列出未覆盖项、未决冲突、缺题和排除原因。问题次数按轮累计，排除数量按最终结果统计。
- 先检查题型、编号、选项和答案范围。客观题审核只提供题干、选项和原文，隐藏预设答案与解析。判断题以布尔值核对，导出时沿用离线题库的选项下标。简答题核验参考要点。默认规则只识别本地模板，开放式语义审核需要远程模式。审核结论仅表示与所给资料的一致程度。
- 所有批次汇合后，对规范化题干做哈希判重。同一摘录最多使用一次。同考点、答案要点和认知层级的题目再比较向量，余弦相似度达到 0.90 判重。向量不可用时保守去重。优先保留未改动的通过项，其次优先保留出处多的题目。
- 初审记为第 0 轮，每项最多修复两轮，补检索也占用轮次。段落可回退到原文摘录。题目只补出错或缺失的位置，优先选本章未覆盖的知识点。修复后重新审核。最终仍缺题或缺章时，已有成果按 `PARTIAL_SUCCESS` 交付。完全没有合格内容时返回 `FAILED / NO_DELIVERABLE`，保留审核报告，不发布空 ZIP。
- 重新生成单章或单批时，服务端锁定项目、校验版本并递增版本号。其他已接受的部分直接复用，只做证据与全局重复检查，不再次调用生成或审核模型。原下载链接失效，建议先保存旧 ZIP。本地模板在输入相同时可能给出相同内容。
- `artifact` 保存题目修订，`validation_record` 保存对应轮次、检查目标、结果、问题和处置动作。发布前再次核对任务版本、运行令牌与租约。只有当前版本已通过的内容可以进入下载包。

### 模型与预算

- **按题续审**　审核时按题号、段落、操作和轮次保存判定及有效修复输出。重试时校验已核实的证据、输入、模型、端点、提示版本和 24 小时有效期。恢复后仍按原顺序执行跨批去重并重新计算覆盖率。发布和清理检查点在同一事务内完成。
- **模型故障**　请求超时取模型配置与本轮剩余时限的较小值。连续 3 次临时通信故障后，当前进程暂停模型请求 5 秒，然后允许一次探测。熔断拦截不计调用额度，已发送但没有用量的请求保守保留预留值。模型失败不会自动变成规则审核通过。
- **部署边界**　同一业务库的所有工作进程需使用相同的模型、桶、向量前缀及调度配置。调度器直接扫描数据库，单独切换 MQ 命名空间无法隔离共用数据库中的任务。不同环境必须使用独立数据库。

- 如需本机真实推理，按 [M7 启动说明](evaluation/m7/README.md) 安装独立的可选适配器。前端标明当前模型和提示版本。脚本只监听本机，模型权重不进入仓库。

- 默认 `MODEL_MODE=stub`，规划按可用知识点的稳定顺序分组，重点词用于调整摘录和题目优先级。页面显示模拟调用与估算 Token，没有真实模型费用。
- 如需远程规划、生成与审核，在项目根目录的 .env 设置 `MODEL_MODE=openai`、`MODEL_BASE_URL`（如服务商提供的 API 根地址，含 /v1）、`MODEL_NAME` 和 `MODEL_API_KEY`，再重启后端。服务需支持 /chat/completions、JSON 对象输出和 max_tokens。使用自己信任的 HTTPS 服务。启用后，目标、概念目录、冲突说明、章节重点、已分配原文摘录及待审核的内容会发送给该服务。密钥仅由服务端读取。小模型可能返回不合格甚至泄露答案的题目，演示建议先用本地模式。文本抽取和默认归并在本地完成。另设 `SEMANTIC_MERGE=true` 时，分析阶段会在大纲确认前向所配置的模型发送最多 8 对候选原句。默认关闭此选项。
- 每个项目默认共用 60 次调用额度，含可选语义归并、规划、生成、远程审核、局部重规划和重写，Token 预算为 100000。可在 .env 设置 `MODEL_CALL_BUDGET`、`MODEL_TOKEN_BUDGET`、`MODEL_TIMEOUT_SECONDS`。每次调用前通过项目行锁预留次数和 Token，释放事务后请求模型，返回后按 usage 结算。超时、进程崩溃或未返回用量时保留预留额。Token 预估并非服务商账单上限。未分到可出题证据的批次直接记录缺口，不发起模型调用。
- 规划或生成超预算时项目进入 FAILED，子任务显示 BUDGET_EXCEEDED，停止本轮未完成任务。提高服务端预算并重启后可以重试。已完成的章节与批次不重新生成。审核期间耗尽额度则保留通过项，在报告中标明审核预算不足。用量记录复用 project.usage_json，大纲复用 project.plan_json。

## 多文档检索与引用

- 推荐用目标“解释星桥队列 v2 默认投递规则”体验。单独上传 01 和 02 应合并重试上限，保留两个出处。新建另一个项目，一次上传 [三份资料](evaluation/fixtures/) 对比。03 引入 v1 范围和 v2 冲突。争议双方、依赖争议次数的推算和旧版陈述只展示在归并列表及报告中。
- 文件按 SHA-256 复用。每份文件单独解析、提取候选。归并按文件 ID、片段顺序、句子位置串行处理。每条陈述记录全部来源，包括 UTF-16 半开区间偏移和原文短引。生成时固化来源、片段哈希，提交前重新核对原文。
- 归并以标准化文字、条件和有限别名规则为准，处理定义、数值、部分肯定与否定关系及重试口径。范围主要识别 v1、v2 等显式版本标记。复杂同义改写或隐含冲突可能漏判，向量相似度不直接决定两条陈述是否等价。启用语义归并需要 `MODEL_MODE=openai` 和 `SEMANTIC_MERGE=true`。服务端按显式概念和范围分组，本地 BGE 召回相似陈述，请模型判定疑难项。校验未通过则分别保留出处。
- 选择概念可优先查看已绑定原文。查询同时走 MySQL ngram 全文与术语精确匹配、Qdrant 片段与陈述近邻。每路按片段去重，以 RRF 累加 1 / (60 + 名次)，补齐相邻段落，正文预算 8000 字符。向量结果按用户、项目、索引版本过滤，再回表验证可见性。
- 本地 BGE-small-zh-v1.5 量化模型启动时探测维度，实测 512 维。Qdrant 使用余弦距离。以 QDRANT_PREFIX 区分不同数据库，默认 studyforge_，测试为 sf_tests_。三个集合分别为 document_chunks、knowledge_claims 和 quiz_questions。索引只保存向量与过滤元数据。
- 归并和题目通过校验时，写入同一事务的 INDEX 任务。独立扫描器每批处理最多 16 条，按集合、行 ID、版本生成稳定 UUID。失败延后重试，恢复后自动补齐。服务不可用时仍可使用绑定证据和关键词，生成报告注明降级。项目软删除后 API 立即失效，后台清除三套向量。历史数据库行保留，MinIO 对象默认保留，可配置删除后的保留期。
- 升级前的项目保留原有下载和引用。旧版已确认或已生成的资料只回填片段和已有题目索引，不自动重写历史成果。需要完整归并时请新建项目。

## 任务如何恢复

1. 上传后点击解析。MySQL 在同一事务内更新项目状态并为每份资料创建版本 0 的 PARSE 子任务。所有解析均成功后，仅创建一次 MERGE 任务。归并完成后由 PLAN 任务规划大纲，成功后进入 WAIT_CONFIRM，等待时不占用线程。
2. 确认大纲冻结版本 1，依次执行 GENERATE、VALIDATE、EXPORT。每步提交结果、检查点和下一步任务。生成草稿经过原文摘录、引用、答案下标检查后才可预览。导出失败重试时只读取已通过的产物。
3. 默认每 350 毫秒扫描到期任务，RocketMQ 消息只含 id 和 version。非法消息仅保存摘要、原因和时间，写入或确认已存在后才应答。未能发送会自动补投，已投递但 15 秒未被领取会再次调度。Redis Lua 令牌桶同时限制全局和单用户投递，满载时延后调度。文件处理和内容生成使用独立的有界线程池。
4. 工作线程领取时取得执行令牌，每 2 秒续租。进程退出后，过期租约通过扫描恢复。临时异常自动重试最多 3 次，间隔为 1、2、4 秒加随机抖动。永久输入错误直接提示用户。取消或删除项目会撤销在途任务提交权限。
5. 重启后重新登录即可查看进度。任务允许重复投递，同一阶段只接受一次有效提交。失败后可在“解析详情”或“生成详情”中展开“失败记录”，查看最近 100 次终态失败以及是否发起过重试。
6. 分析与确认生成各有独立的 30 分钟总时限（TASK_DEADLINE_SECONDS）。排队、自动重试和阶段切换共享时限。等待人工确认不计时，手动重试重新计时，累计用量保留。
7. 上传原件和写入 ZIP 前先在 MySQL 登记，业务事务成功时结算。未发布的遗留对象在 3 小时宽限期后可回收。移除资料时异步清理对应对象。项目删除默认保留历史对象（OBJECT_RETENTION_DAYS=-1），设为非负整数会在新删除项目的保留期结束后移除原件和各版 ZIP。详见[清理策略与异常排查](evaluation/m10/README.md)。

配置见 [.env.example](.env.example)。`TASK_GLOBAL_RATE` 和 `TASK_USER_RATE` 默认每秒 20 和 4 次，按每秒额度设置桶容量。`TASK_LEASE_SECONDS` 默认 30 秒，最短 6 秒。共用基础设施的不同数据库使用不同 `TASK_NAMESPACE`，隔离主题、消费组和限流键。规划及生成使用独立有界线程池，单实例默认两个执行线程。

## 工程结构

| 位置 | 内容 |
|---|---|
| [server](server/) | Java 21、Spring Boot 3、Spring Security、MyBatis-Plus、Flyway |
| [client](client/) | Vue 3、TypeScript、Vite，含登录注册和工作台 |
| [docker-compose.yml](docker-compose.yml) | 默认 MySQL 8、MinIO、Redis、RocketMQ、Qdrant |
| [V1 迁移](server/src/main/resources/db/migration/V1__users_and_projects.sql) | 用户与项目表、外键、索引。后续表按阶段追加迁移 |
| [V2 迁移](server/src/main/resources/db/migration/V2__single_document.sql) | document、document_chunk、artifact、export_file |
| [V3 任务表](server/src/main/resources/db/migration/V3__durable_tasks.sql) · [V4 升级](server/src/main/resources/db/migration/V4__resume_legacy_outlines.sql) | 子任务、调度与租约索引，补齐 M1 待确认项目的解析记录 |
| [任务调度与状态机](server/src/main/java/dev/studyforge/task/) · [阶段处理](server/src/main/java/dev/studyforge/project/PackageWork.java) | 投递、领取、续租、重试、进度与内容提交 |
| [解析器](server/src/main/java/dev/studyforge/document/SourceParser.java) · [单章生成](server/src/main/java/dev/studyforge/generation/StudyPack.java) · [离线模板](server/src/main/resources/offline/quiz.html) | M1 内容处理与导出 |
| [知识归并](server/src/main/java/dev/studyforge/knowledge/) · [检索与索引](server/src/main/java/dev/studyforge/retrieval/) | V5 增加概念、陈述、证据与索引状态，V6 创建 MySQL 中文全文索引 |
| [规划与编辑](server/src/main/java/dev/studyforge/project/PlanService.java) · [生成](server/src/main/java/dev/studyforge/generation/AgentExecutor.java) · [用量](server/src/main/java/dev/studyforge/generation/CallBudget.java) | 结构化大纲、分配考点、按章汇合、预算预留与结算 |
| [审核](server/src/main/java/dev/studyforge/generation/QualityReview.java) · [独立作答](server/src/main/java/dev/studyforge/generation/Critic.java) · [V7 迁移](server/src/main/resources/db/migration/V7__validation_record.sql) | 逐项审核、跨批判重、有限修复和审核记录 |
| [请求追踪与监控](server/src/main/java/dev/studyforge/ops/) · [任务事件](server/src/main/java/dev/studyforge/task/TaskEvents.java) · [V10 迁移](server/src/main/resources/db/migration/V10__trace.sql) | 请求标识、提交后失败计数、模型耗时与清理积压 |
| [审核检查点](server/src/main/java/dev/studyforge/generation/ReviewCheckpoints.java) · [模型熔断](server/src/main/java/dev/studyforge/generation/ModelCircuit.java) · [证据规则](server/src/main/java/dev/studyforge/generation/EvidenceRules.java) · [V9 迁移](server/src/main/resources/db/migration/V9__review_checkpoints.sql) | 分项判定、修复结果复用、熔断恢复与规则复核 |
| [时限与失败归档](server/src/main/java/dev/studyforge/task/TaskRecovery.java) · [对象清理](server/src/main/java/dev/studyforge/project/ObjectJournal.java) · [V8 迁移](server/src/main/resources/db/migration/V8__recovery.sql) | 跨阶段时限、失败历史和对象写入登记 |
| [演示样本与预期结果](evaluation/README.md) | 有意设计的重复、互补、版本差异和冲突资料 |

<a id="start"></a>

## 从新环境启动

需要 JDK 21、Maven 3.9、Node.js 22.12+ 和 npm，以及 Docker Compose v2 或独立的 MySQL 8、MinIO、Redis、RocketMQ 和 Qdrant。下列命令从项目根目录执行。用 `mvn -v` 确认 Maven 使用 JDK 21。Windows 如有多个 JDK，可在当前终端设置 `$env:JAVA_HOME` 与 `$env:PATH`。

1. 如果还没有 `.env`，复制 [.env.example](.env.example) 并给 `MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD` 和 `MINIO_ROOT_PASSWORD` 设置不同的随机字母数字串（建议至少 24 位）。从 M0 升级时请保留原数据库配置，补齐 MinIO 配置。不要提交此文件。默认仅绑定本机回环地址。

   ```powershell
   if (!(Test-Path .env)) { Copy-Item .env.example .env }
   # 编辑 .env 后运行
   docker compose config -q
   docker compose up -d mysql minio redis namesrv broker qdrant
   docker compose ps
   ```

   如果使用已有 MySQL，从上面的启动命令去掉 mysql，准备专用空库与该库的读写、建表和迁移权限，在 `.env` 配置 MYSQL_HOST、MYSQL_PORT、MYSQL_DATABASE、MYSQL_USER、MYSQL_PASSWORD。Flyway 建表，数据库本身需要预先存在。

   只需要 MinIO 时执行 `docker compose up -d minio`。首次启动通过 [Dockerfile](infra/minio/Dockerfile) 编译固定版本的 MinIO，需访问 Go 模块代理，可能耗时几分钟。已有可用镜像时，可将 `MINIO_IMAGE` 设为镜像名并运行 `docker compose up -d --build minio`。旧配置若无法拉取 `minio/minio`，请清空该变量后重建。SDK 默认连接 127.0.0.1:19000，首次写入创建私有桶。连接独立服务时配置 MINIO_ENDPOINT、MINIO_ACCESS_KEY、MINIO_SECRET_KEY、MINIO_BUCKET。

2. 在第一个终端启动后端。应用从项目根目录或 server 运行时均能读取根目录的 `.env`。默认 API 地址为 `http://127.0.0.1:9090/api/v1`。

   ```powershell
   Set-Location server
   mvn spring-boot:run
   ```

3. 在第二个终端启动前端。开发服务器将 `/api` 代理给本机后端。打开 [工作台](http://127.0.0.1:5173)，选择“创建账号”。

   ```powershell
   Set-Location client
   npm ci
   npm run dev
   ```

4. 终端中 Ctrl+C 停止前后端。在项目根目录用 `docker compose stop` 停止容器并保留数据卷。已有数据卷不会因修改 `.env` 自动重设口令。

### 中间件

宿主机应用连接 `127.0.0.1:9876`，Broker 发布本机地址和 10911 端口。首次启动需要等待 Broker 注册，首次投递可能需要数秒。broker-storage 初始化卷权限后正常退出。Redis 宿主机端口默认为 16379。Qdrant 默认连接 `http://127.0.0.1:16333`。可通过 QDRANT_URL 指定独立服务。初次构建会下载模型和 ONNX Runtime 依赖。

<a id="help"></a>

### 常见问题

| 现象 | 建议检查 |
|---|---|
| API 连不上或登录后返回 403 | 先访问 [默认会话接口](http://127.0.0.1:9090/api/v1/auth/session)。修改 SERVER_PORT 后重启 Vite。登录后刷新 CSRF，后端重启后重新登录。 |
| MySQL 拒绝连接或 Flyway 无法迁移 | 用 `docker compose ps` 确认健康，核对已有卷初始化时的用户名和密码，以及目标库权限。新口令不会自动更新旧卷。保留原卷并先备份。 |
| 上传或下载失败 | 检查 MinIO 端口、桶和认证。上传原件在解析时复核长度和 SHA-256，校验失败可在资料页移除后重新上传。ZIP 校验失败请重新生成。 |
| 任务一直等待 | 看生成详情中的阶段和投递状态。WAIT_CONFIRM 等待用户确认。其他待执行任务检查 `docker compose ps` 及 `docker compose logs --tail 60 namesrv broker redis`。不同数据库应隔离 TASK_NAMESPACE、QDRANT_PREFIX 和 MINIO_BUCKET。 |
| 报告提示向量降级或模型超时 | 检查 Qdrant 和本地模型健康。向量降级仍可查 SQL，索引异步补齐。模型超时可在恢复后重试，检查剩余预算。 |
| 有题目未交付 | 先看报告中的冲突、证据与修复结果。资料不足时可补充可靠资料后新建项目。缺题不代表下载损坏。 |

本机演示结束后用 Ctrl+C 停止各服务，按上文停止容器。关闭开发环境不会清空数据卷，后台清理在应用运行时执行。[风险与数据保留](evaluation/m10/README.md)中列出了具体边界。

## 接口约定

路径前缀为 `/api/v1`。先请求 `GET /auth/session` 获取当前用户名和 csrf。客户端保留 HttpOnly 会话 Cookie，所有写请求附带 `X-CSRF-TOKEN` 请求头。登录或退出后重新获取会话。单进程开发版重启后需重新登录。

| 接口 | 约定 |
|---|---|
| GET /auth/session | 匿名时 username 为 null |
| POST /auth/register | JSON 含 username、password，成功 201，重名 409。用户名为 3～32 位字母、数字或下划线，转小写。密码至少 8 字符且不超过 72 个 UTF-8 字节，BCrypt 存储 |
| POST /auth/login | 表单编码 username、password，成功 204，失败 401 |
| POST /auth/logout | 退出会话，成功 204 |
| POST /projects | JSON 见下例，返回 201 和新建的 DRAFT |
| GET /projects?page=1&size=9 | 分页返回 items、total、page、size，按更新时间和 ID 倒序 |
| GET /projects/{id} | 仅当前用户的可见项目，找不到或不属于自己时均为 404 |
| DELETE /projects/{id} | 按所有者软删除，成功 204，删除后不再出现在详情和列表 |

```json
{
  "title": "消息队列复习",
  "goal": "区分首次投递和重试次数",
  "options": {
    "handbook": true,
    "quiz": true,
    "targetWords": 6000,
    "questionCount": 20
  }
}
```

选择至少一种产物。手册目标为 1～100000 字，题库为 1～100 题。未选的产物数量归零。提交时不接受客户端指定所有者。

### 资料与任务接口

以下路径相对 `/api/v1/projects/{projectId}`。均校验项目所有权，生成前后的重复确认返回当前进度。数据库只在写入阶段加锁，不跨对象存储请求持有行锁。

| 方法与路径 | 行为 |
|---|---|
| POST /documents | multipart/form-data 的 file 字段，同一项目相同 SHA-256 复用，前端多选后逐份提交，开始分析后禁止新增 |
| DELETE /documents/{id} | 草稿、解析失败或取消解析后移除原文件 |
| POST /analyze | 返回 202 和进度快照，Location 指向状态查询。解析失败查看子任务错误，可移除重传 |
| GET /outline | 资料、陈述、来源、plan、usage、remote、quality、导出 ID |
| PUT /outline | 传入当前 revision 和 chapters 数组。每章包含 title、focus、conceptIds、words、questions。返回新修订 |
| GET /search?q=问题&conceptId=可选概念编号 | 在当前项目内检索。返回 degraded、命中片段、出处、绑定标志及融合分数 |
| POST /confirm | 传入当前 revision，未编辑的版本 0 可空请求体。返回 202，重复确认复用同一组任务 |
| GET /failures | 最近 100 条终态失败，按时间倒序，含任务 ID、阶段、错误码、失败与手动重试时间。其他用户或已删除项目返回 404 |
| GET /status | 项目 ID、版本、当前状态、阶段、完成数、总数、失败数、子任务和时间 |
| GET /events | SSE 的 progress 事件，先发当前快照，再推送变化，等待确认或进入终态后关闭 |
| POST /cancel | 取消当前活动任务，返回最新快照 |
| POST /tasks/{taskId}/retry | 仅允许当前阶段的失败或取消任务，返回 202，不重跑已成功的阶段 |
| GET /report | 当前版本结构化审核结果与 Markdown 摘要，无报告或项目不属于当前用户时返回 404 |
| POST /regenerate | 传入 `{"version":1,"target":"QUIZ:2:1"}` 重做第 2 章第 1 批题，或用 `CHAPTER:1` 重做第 1 章手册。受理返回 202，版本过期返回 409，目标不存在返回 400 |
| GET /artifacts | 返回手册、题目和报告预览 |
| GET /evidence/{id} | 返回证据 ID 对应的文件、位置、摘录和原文片段 |
| GET /exports/{id} | 校验归属、当前版本、长度及 SHA-256 后提供 ZIP 文件，完整性校验失败返回 502 |

项目软删除后 API 不再提供项目或下载，历史对象按删除时的配置保留。

## M14～M17 运行说明

- 进度在事务提交后触发。Redis Pub/Sub 只广播项目变更，订阅者按项目共享 MySQL 读请求。每 10 秒对账，慢连接只保留最新待发快照，终态优先。Redis 通知无法替代共享登录会话。
- 生成器结合章节名、重点和目标检索。首次选材时 [V12](server/src/main/resources/db/migration/V12__evidence_rank.sql) 新增的项目字段保存片段名次和降级标记。多批题目和重试沿用已确认大纲的选材顺序。
- 局部重规划只改变失败题位的证据分配，不能改章节或题量。模型异常、编号越界、重复分配或预算不足时按规则回退，修复内容仍需审核。质量报告中可查看重规划方式及分配数量。
- 运行可选的本地 Qwen 固定样例前，按 [M7](evaluation/m7/README.md) 准备模型权重及 Node 依赖，确保 19107 端口空闲。项目根目录执行 `node evaluation/m17/loopback.mjs`，适配器使用临时密钥和回环地址。

## M18～M23 运行说明

- 原文和 UTF-16 引用位置保持不变。新解析的资料使用[共用事实规则](server/src/main/java/dev/studyforge/knowledge/FactRules.java)，识别常见权限、否定、中文数字与时长。已有项目不会自动重新解析，建议在旧任务完成后升级。审核检查点指纹升级为 review-v2，旧判定不能直接复用。
- 学习目标可以写成「复习线程池、拒绝策略、队列容量」。最多核对 8 个短语，按章节额外发起最多两次检索，用 RRF 合并结果，命中片段优先。报告列出成品与绑定原句共同出现的短语、证据编号和待核对项。字面命中不能衡量讲解质量，不会自行改动大纲或交付状态。
- 每轮为至多 8 个失败题位与 12 个候选求最大匹配。无效的模型分配回退到本地方案。证据失效、重复或证据不足时换来源，题目格式、答案等问题可以沿用可靠原文改写。所有改写仍需审核。
- 解析和导出共享两个线程，归并单独一个线程，规划、生成、审核共享两个线程。每池等待队列容量 16。每个服务实例内的远程对话并发由 `MODEL_CONCURRENCY` 控制，默认 2，可设 1～32。许可等待上限 2 秒，并受模型超时和项目剩余时间限制。等待失败不扣预算。此限制不覆盖本机嵌入推理。
- 未分类异常、数据约束冲突和 SQL 语法错误停止自动重试。临时连接、数据库锁冲突等沿用原任务重试上限。章节和题批保存时遇到明确的锁冲突，会先用已有结果重试一次事务提交，重新校验租约。可按 trace 查找失败类型和应用代码位置。新增指标 `studyforge_model_admission_rejected_total` 和 `studyforge_review_decisions_total` 记录等待失败及检索、重规划、目标核对结果。按执行次数计数，重试可能重复计入。

## 测试和验收

`GET /health` 返回 `UP` 表示进程可响应。`GET /ready` 使用后台探测结果，依赖可用时返回 200，采样失败或过期时返回 503。向量和模型服务故障单独处理。[监控与处置](evaluation/hardening/README.md)包含采集配置、告警测试与故障演练结果。

[M12 验收](evaluation/m12/README.md)覆盖自动重试、手动恢复和监控隔离。遇到任务失败，先复制失败记录中的请求标识，或从响应头获取 `X-Trace-Id`，再按 `trace=` 检索服务端日志。`GET /ops/prometheus` 默认关闭，配置单独的 `METRICS_TOKEN` 后使用 Bearer 令牌采集。

[M11 验收](evaluation/m11/README.md)对照审核中断前后的调用量与交付内容，可运行 `node evaluation/m11/report.cjs` 离线复核。[M10 验收](evaluation/m10/README.md)覆盖恢复和清理。[M9 实测](evaluation/m9/README.md)包含空库迁移、真实中间件回归、Chrome 完整与部分交付、规则及本地千问的压测记录。使用 `node evaluation/m9/report.cjs` 可离线重算统计表。真实模型的内容质量对照见 [M7](evaluation/m7/README.md)，故障演练见 [M6](evaluation/m6/README.md)。下列命令运行后端测试、Spotless 格式检查、JaCoCo 覆盖率门禁、前端组件测试和生产构建。与 [CI 工作流](.github/workflows/ci.yml) 使用相同的构建目标。

```powershell
Set-Location server
mvn clean verify
Set-Location ../client
npm ci
npm test
npm run build
```

默认用 H2 MySQL 兼容模式、内存对象存储和进程内投递运行 HTTP 集成测试，跳过真实 Redis 限流和进度广播、RocketMQ 异常消息隔离、Qdrant 故障及检索基准测试。Flyway 使用相同的迁移脚本，测试库的 JSON 列替换为文本列。可在 server 目录切换到独立 MySQL 8 空库复验，测试会迁移并写入随机账号，请勿指向业务库。

```powershell
$env:SF_TEST_URL = 'jdbc:mysql://127.0.0.1:13306/studyforge_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true'
$env:SF_TEST_USER = 'studyforge_test'
$env:SF_TEST_PASSWORD = Read-Host '测试库密码' -MaskInput
$env:SF_TEST_JSON_TYPE = 'JSON'
mvn test
```

- [KnowledgeTest](server/src/test/java/dev/studyforge/KnowledgeTest.java) 检查同义陈述、补充信息、证据偏移、RRF。ProjectFlowTest 检查三文件冲突样本与删除后隔离，启用真实 Qdrant 时还会重放索引写入并断言没有重复点。
- [TasksTest](server/src/test/java/dev/studyforge/task/TasksTest.java) 覆盖重复投递、超时补投、过期令牌、版本变化、取消和重试上限。完整联测需要先启动 Redis、NameServer、Broker、MinIO 和 Qdrant，在以上命令的 mvn test 之前设置 `$env:SF_TEST_TRANSPORT='rocket'`、`$env:SF_TEST_QDRANT='true'` 和下文的 MinIO 测试变量。测试主题为 StudyForgeTests_Tasks。
- [ProjectFlowTest](server/src/test/java/dev/studyforge/ProjectFlowTest.java) 启动真实 HTTP 端口，用两个独立 Cookie 会话验证注册、登录、分页、双向读写隔离、软删除、退出、输入校验、重复确认、失败重试和 SSE 重新订阅。
- [StudyPackTest](server/src/test/java/dev/studyforge/StudyPackTest.java) 验证 PDF 空白页定位、标题与段落、异常文件、按需打包和离线内容编码。默认使用内存对象存储。运行真实 MinIO 联测时，设置 `$env:SF_TEST_MINIO='true'` 和 `$env:MINIO_BUCKET='studyforge-m1-tests'`，确保测试专用的 MinIO 配置可用后再执行 `mvn test`。
- [AgentClientTest](server/src/test/java/dev/studyforge/AgentClientTest.java) 使用本地 HTTP 模拟接口测试结构化响应及用量结算。ProjectFlowTest 覆盖确认前零产物、版本冲突、越权、重复确认、多章节汇合与预算耗尽。
- [StubModel](server/src/main/java/dev/studyforge/infrastructure/StubModel.java) 是本地确定性模型桩，支持正常、超时、缺字段、无效引用与冲突五种场景。测试不发起模型请求。
- 人工验收可在普通和隐私窗口分别创建用户 A、B，分别保存项目，刷新后只能看到本人的项目。删除 A 的项目，B 的项目保持不变。
