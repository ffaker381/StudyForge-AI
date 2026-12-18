# M9 工程验收与本机压测

> 本页及同目录审查、实现图和基准补丁记录 V7 时代的 M9 快照。基线补丁只适用于当时的源码。V8 增加两张表、任务总时限和对象清理，见 [M10](../recovery/README.md)。历史压测不能作为新版本实测。

[项目首页](../../README.md) · [系统、ER 和时序图](architecture.md) · [代码审查与风险](review.md)

**结果**　同机规则模式，8 并发读取已完成项目进度，400 次请求的 P95 从 17.29 ms 降至 8.41 ms，下降约 51.4%。4 并发生成学习包前后均为 0.638 包/秒。进度查询的提速没有带来可辨认的整包吞吐提升。真实模型另测 3 个包，各 8 题，耗时 44.28～49.93 秒。

## 2026-12-17 实测

[优化前原始记录](runs/before.json) · [优化后原始记录](runs/after.json) · [本地千问原始记录](runs/qwen.json) · [负载脚本](load.cjs) · [统计脚本](report.cjs)

| 模式 | 对象 | 并发 | 样本 | 成功数/s | P50 ms | P95 ms | 错误率 | 排队上界 P50 / P95 ms |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| before | status | 1 | 400 | 70.864 | 13.89 | 16.18 | 0.0% | — |
| before | status | 4 | 400 | 263.267 | 14.54 | 18.98 | 0.0% | — |
| before | status | 8 | 400 | 572.236 | 13.15 | 17.29 | 0.0% | — |
| before | package | 1 | 3 | 0.304 | 3191.47 | 3525.3 | 0.0% | 345 / 550 |
| before | package | 2 | 6 | 0.467 | 4061.12 | 4411.96 | 0.0% | 424 / 1036 |
| before | package | 4 | 12 | 0.638 | 6002.22 | 6394.15 | 0.0% | 641 / 1812 |
| after | status | 1 | 400 | 233.253 | 4.15 | 5.4 | 0.0% | — |
| after | status | 4 | 400 | 905.319 | 4.04 | 6.58 | 0.0% | — |
| after | status | 8 | 400 | 1601.446 | 4.32 | 8.41 | 0.0% | — |
| after | package | 1 | 3 | 0.284 | 3535.89 | 3612.11 | 0.0% | 298 / 625 |
| after | package | 2 | 6 | 0.47 | 4163.05 | 4485.28 | 0.0% | 450 / 1046 |
| after | package | 4 | 12 | 0.638 | 5888.64 | 6398.8 | 0.0% | 628 / 1775 |
| qwen | package | 1 | 1 | 0.023 | 44283.09 | 44283.09 | 0.0% | 393 / 7562 |
| qwen | package | 2 | 2 | 0.04 | 48497 | 49930.91 | 0.0% | 428 / 14236 |

| 模式 | 堆峰值 MiB | 慢查询增量 | ≥100ms 摘要增量 | 接口窗口语句增量 | 包数 | 调用 | Token |
| --- | --- | --- | --- | --- | --- | --- | --- |
| before | 186.16 | 0 | 1 | 8433 | 21 | 105 | 114485 |
| after | 187.96 | 0 | 1 | 1224 | 21 | 105 | 114485 |
| qwen | 179.04 | 0 | 0 | — | 3 | 80 | 34280 |

- **环境**　Windows 11，Ryzen 9 8940HX，16 核 32 线程，16 GB 内存，RTX 5060 Laptop，JDK 21.0.10，服务端堆 256～768 MiB，Node 26.13.1。MySQL 8.0 独立容器，Redis、RocketMQ、Qdrant、MinIO 复用本机 Compose。前后两次均从新 MySQL 卷启动，应用和压测脚本同机。测试顺序为 before、after、浏览器样例、qwen。Qwen 使用 after 的数据库和独立对象桶、任务命名空间和集合前缀。
- **status**　规则模式生成 1 个预热包，再顺序读 80 次。单会话反复请求同一项目的 GET /status，含身份检查、查询、HTTP 传输、JSON 解析和状态断言。每档 400 次，固定并发、完成后立即补下一次。测的是直连 API，不含 Vite、浏览器渲染或 SSE 长连接。P50/P95 为成功样本排序后向上取整的名次。
- **package**　[3 份 Java 资料](../local-model/java/)，目标 1,200 字、8 题、手册加题库。每个独立账号从建项目开始，逐份上传、解析、每 150 ms 轮询、立即确认、获取产物并检查 8 题、下载 ZIP 并检查 PK 文件头。登录和人工等待不计时。每档规则模式 3 轮，Qwen 每档 1 轮。吞吐用成功总数除以各轮墙钟耗时之和。错误率以尝试总数为分母。此处要求完整交付，部分成功也算失败。
- **排队观测**　记录每个子任务首次观测到 RUNNING 或 SUCCEEDED 时的 updatedAt 减 createdAt，逐档合并所有子任务。心跳会更新记录，短任务可能先被看到成功，因此是包含部分执行时间的等待上界。不能从 14,236 ms 推断 MQ 本身的排队时间。没有增加业务字段。
- **数据库与内存**　独立库的 Slow_queries 计数差，默认阈值 10 秒。另取 performance_schema 中最大耗时达到 100 ms 的语句摘要种类数增量，历史已跨阈值的同类语句不会再计数。接口窗口语句增量含调度与事务控制，不能当作业务 SELECT 精确次数。jstat 每秒采集 S0U、S1U、EU、OU 之和，取采样最大值，含预热，不含堆外和显存。
- **模型**　before / after 走规则实现，调用和 Token 是内部计数与估算。qwen 为 [Qwen3-4B-Instruct-2507-Q4_K_M](../local-model/README.md) 本机串行推理，使用项目用量记录，3 包共 80 次、34,280 Token。未调用付费服务。3 次观测无法估计稳定尾延迟，也不衡量题目正确率。内容对照与独立样例见 [M7](../local-model/README.md)。
- **瓶颈与边界**　[Tasks.snapshot](../../server/src/main/java/dev/studyforge/task/Tasks.java) 将项目校验和任务读取合并，避免每次刷新开启事务与重复往返。[PackageWork](../../server/src/main/java/dev/studyforge/project/PackageWork.java) 按项目批取片段供审核，无逐条查库。两项随同其他修正一起上线，未单独拆分贡献。整包仍需多轮调度、解析、审核与对象存取，单并发整包 P50 还有上升。仅覆盖 API 1/4/8、规则生成 1/2/4、本地模型 1/2 并发，不宣称饱和容量、线上 SLA 或长时间稳定性。

## 复现

从仓库根目录执行。只查看本次结果用 `node evaluation/performance/report.cjs`，不需要服务。下列负载会创建测试账号和对象，覆盖对应 runs 文件。使用专用本机环境。先按[启动指南](../../README.md)准备 .env，MYSQL_DATABASE 默认 studyforge，端口 13306。只启动共享依赖，避免已有 MySQL 占用测试端口。

```powershell
docker compose up -d minio redis namesrv broker qdrant
# after 用 sfm9final，before 换成 sfm9。每轮用新卷，不能同时占用 13306
docker compose -p sfm9final up -d --wait mysql
Set-Location server
mvn -ntp -B clean package -DskipTests
Set-Location ..
$env:SERVER_PORT='19109'
$env:TASK_NAMESPACE='SFM9after'
$env:MINIO_BUCKET='sf-m9-after'
$env:QDRANT_PREFIX='sf_m9_after_'
$env:MODEL_MODE='stub'
java -Xms256m -Xmx768m -jar server/target/studyforge-server-0.1.0-SNAPSHOT.jar
```

另开 PowerShell 7，确保 JDK 的 jstat 和 docker 在 PATH。确认后端就绪，且 19109 是本次启动的测试服务。

```powershell
$serverPid=(Get-NetTCPConnection -LocalPort 19109 -State Listen).OwningProcess
node evaluation/performance/load.cjs after $serverPid sfm9final
node evaluation/performance/report.cjs
```

- **before**　另用一份干净的源码副本，在根目录 `git apply --check evaluation/performance/baseline.patch` 后 `git apply evaluation/performance/baseline.patch`。该[历史差异](baseline.patch)仅供隔离基准，包含旧版的完整性处理，不用于日常运行。旧版无新增测试所用的构造方法，用 `mvn -ntp -B clean package "-Dmaven.test.skip=true"` 构建。用 base 替换上述命名空间、桶和前缀中的 after，执行 `node evaluation/performance/load.cjs before $serverPid sfm9`。复测时请重新读取 PID。
- **qwen**　使用当前版，先按 [M7](../local-model/README.md) 启动本地适配器，确认 /health。用 qwen 替换上述三个隔离名称中的 after。删除当前终端的 MODEL_MODE 环境变量，设置 `$env:SPRING_CONFIG_ADDITIONAL_LOCATION='file:./.local/m7.env[.properties]'` 再启动 Java。仅使用回环模型地址。执行 `node evaluation/performance/load.cjs qwen $serverPid sfm9final`。
- **停机**　每次先 Ctrl+C 停止服务，再用对应项目名执行 `docker compose -p sfm9final stop mysql`。保留卷，不要清空已有库。共享服务如果还有预览在使用，保持运行。

## 交付核验

1. [后端测试](../../README.md)使用独立 MySQL 测试库和真实 Redis、RocketMQ、Qdrant、MinIO。Maven clean verify 共 41 项，失败、错误、跳过均 0。新目录默认 H2 模式另跑一次，38 项通过、3 项依赖外部服务的测试按条件跳过。[测试计数](runs/checks.json)来自本次 Surefire 报告和构建结果。
2. 将 Git 可发布清单里的源码复制到新目录，另行提供本机 .env，不复制 target、node_modules、模型文件。执行上述 Maven 打包，client 执行 `npm ci --prefer-offline` 和 `npm run build`。空库成功迁移到 V7，BGE 探测 512 维。使用了本机已有镜像、依赖缓存及共享中间件，此项验证新源码目录与空库启动。
3. 新目录 client 使用 `$env:SERVER_PORT='19109'`、`npm run dev -- --port 15179 --strictPort`。在测试驱动目录使用已安装的 Chrome，运行 `npm install --prefix .local playwright-core@1.66.0`，设置 `$env:SF_UI='http://127.0.0.1:15179'`，执行 [node evaluation/retrieval/accept.cjs](../retrieval/accept.cjs)。A 完整交付 10 题并验证离线交互，B 交付 2/10，保留 1 组未决冲突。
4. 执行 [node scripts/check-repository.cjs](../../scripts/check-repository.cjs) 检查 Git 已跟踪与未忽略文件、配置占位、常见密钥格式、模型和缓存路径、所有示例 ZIP 成员及所有 Markdown 文档的本地链接。按 server/src/main、server/src/test、client/src 统计非空行，评测工具另列。检查无法证明任意文件一定不含私有信息，发布前仍需人工复看新增资料与二进制样本。

### 范围复核

沿用工作台、大纲编辑、生成详情和成品预览四个核心视图，11 张业务表、3 个向量集合。发布清单检查覆盖 171 个文件和 10 个示例 ZIP。42 个 Java 主代码文件，server/src/main 4,148 行、server/src/test 1,219 行、client/src 1,551 行，合计 6,918 非空行。评测与辅助脚本另计 1,210 行。未新增页面、业务表、独立服务或向量集合。原计划的规模预算有余量，不以代码行数判断功能完整性。
