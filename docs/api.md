# HTTP API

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
