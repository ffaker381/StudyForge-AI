# 测试与验收

## 快速回归

在仓库根目录执行以下命令。后端默认使用 H2 和本地模型桩，前端使用 Vitest 和 Vite。

```powershell
Set-Location server
mvn clean verify
Set-Location ../client
npm ci
npm test
npm run build
```

## 真实中间件联测

默认用 H2 MySQL 兼容模式、内存对象存储和进程内投递运行 HTTP 集成测试，跳过真实 Redis 限流和进度广播、RocketMQ 异常消息隔离、Qdrant 故障及检索基准测试。Flyway 使用相同的迁移脚本，测试库的 JSON 列替换为文本列。可在 server 目录切换到独立 MySQL 8 空库复验，测试会迁移并写入随机账号，请勿指向业务库。

```powershell
$env:SF_TEST_URL = 'jdbc:mysql://127.0.0.1:13306/studyforge_test?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&allowPublicKeyRetrieval=true'
$env:SF_TEST_USER = 'studyforge_test'
$env:SF_TEST_PASSWORD = Read-Host '测试库密码' -MaskInput
$env:SF_TEST_JSON_TYPE = 'JSON'
mvn test
```

完整联测还需真实 Redis、RocketMQ、MinIO 和 Qdrant。使用一次性数据库、独立对象桶和向量前缀，勿与开发服务共用。环境变量及消息收发检查见 [CI 工作流](../.github/workflows/ci.yml)。CI 先以独立消费组检查就绪和实际投递，再执行全量 `mvn clean verify`，并分别上传 H2 与联测的 JaCoCo 报告。

## 测试入口

- [KnowledgeTest](../server/src/test/java/dev/studyforge/KnowledgeTest.java) 检查同义陈述、补充信息、证据偏移、RRF。ProjectFlowTest 检查三文件冲突样本与删除后隔离，启用真实 Qdrant 时还会重放索引写入并断言没有重复点。
- [TasksTest](../server/src/test/java/dev/studyforge/task/TasksTest.java) 覆盖重复投递、超时补投、过期令牌、版本变化、取消和重试上限。完整联测需要先启动 Redis、NameServer、Broker、MinIO 和 Qdrant，在以上命令的 mvn test 之前设置 `$env:SF_TEST_TRANSPORT='rocket'`、`$env:SF_TEST_QDRANT='true'` 和下文的 MinIO 测试变量。测试主题为 StudyForgeTests_Tasks。
- [ProjectFlowTest](../server/src/test/java/dev/studyforge/ProjectFlowTest.java) 启动真实 HTTP 端口，用两个独立 Cookie 会话验证注册、登录、分页、双向读写隔离、软删除、退出、输入校验、重复启动、失败重试和 SSE 重新订阅。
- [StudyPackTest](../server/src/test/java/dev/studyforge/StudyPackTest.java) 验证 PDF 空白页定位、标题与段落、异常文件、按需打包和离线内容编码。默认使用内存对象存储。运行真实 MinIO 联测时，设置 `$env:SF_TEST_MINIO='true'` 和 `$env:MINIO_BUCKET='studyforge-m1-tests'`，确保测试专用的 MinIO 配置可用后再执行 `mvn test`。
- [AgentClientTest](../server/src/test/java/dev/studyforge/AgentClientTest.java) 使用本地 HTTP 模拟接口测试结构化响应及用量结算。ProjectFlowTest 覆盖自动规划、单独手册和单独题库、越权、重复启动、多章节汇合与预算耗尽。
- [StubModel](../server/src/main/java/dev/studyforge/infrastructure/StubModel.java) 是本地确定性模型桩，支持正常、超时、缺字段、无效引用与冲突五种场景。测试不发起模型请求。
- 人工验收可在普通和隐私窗口分别创建用户 A、B，分别保存项目，刷新后只能看到本人的项目。删除 A 的项目，B 的项目保持不变。

## 离线复核

以下命令在仓库根目录运行。第一项使用 Git 和 unzip（Windows 使用系统 tar）检查当前文件、示例包和本地链接，后两项复算已提交的历史实验数据，不会连接真实模型。

```bash
node scripts/check-repository.cjs
node evaluation/checkpoints/report.cjs
node evaluation/faults/report.cjs
```

另可按[检查点实验](../evaluation/checkpoints/README.md)启动隔离服务，运行 `node evaluation/checkpoints/interrupt.cjs repair`。脚本会实际创建项目，模拟两道缺题和一次审核中断，核对修复调用次数、证据唯一性和续审结果。再执行 `node evaluation/checkpoints/interrupt.cjs handbook` 核对手册错引、缺段、改写被拒和逐字引用。执行 `node evaluation/checkpoints/interrupt.cjs rewrite` 模拟原题超出原文范围，检查同一原文重出一题并复审。上面的离线脚本仅核对历史记录。

更多语料、脚本和测试条件见[评测目录](../evaluation/README.md)。

## 浏览器验收

使用独立测试库和本地规则模式。在仓库根目录执行 `npm install --prefix .local playwright-core`，用本机 Chrome 运行 `node evaluation/ui/java.cjs`。通过 SF_UI 指定前端地址，默认 http://127.0.0.1:15173。脚本会注册独立测试用户、上传三份 Java 资料、核对一次启动和原文引用、下载 ZIP，再刷新检查窄屏布局，断网打开题库并验证收藏持久化。新截图和下载只写入 .local/onepass。
