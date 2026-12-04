# Enterprise Copilot Agent

Enterprise Copilot Agent 是一套提供浏览器工作台的企业客服系统。用户可以查询订单、核对售后政策、登记待审核工单，或生成人工交接草稿。工作台支持 SSE 流式对话、Java 多智能体和 Python LangGraph 三种模式，并展示执行计划、审查结果和工作流轨迹。

Java 端基于 Java 21、Spring Boot 3.4 和 Spring AI 接入 DeepSeek，由 Planner、Executor 和 Critic 完成任务规划、工具调用和结果复核。Python 端使用 FastAPI 和 LangGraph 按售后规则分流，经鉴权的 HTTP 接口回调 Java 查单和事务建单。RAG 提供售后政策依据，MySQL 保存订单、工单和审计记录，Redis 管理跨实例的会话记忆与请求限流。

## 架构

```mermaid
flowchart LR
    Client["客户端"] --> Security["Spring Security<br/>登录会话 / RBAC / CSRF"]
    Security --> API["Spring MVC<br/>同步 JSON / SSE / 多智能体"]
    API --> Guard["请求校验<br/>Redis + Lua 限流 / 提示词护栏"]
    Guard -->|同步 / SSE| Agent["现有对话链路<br/>Spring AI ChatClient"]
    Guard -->|multi-agent| Planner["Planner<br/>意图分流 / JSON 计划"]
    Guard -->|langgraph| Bridge["Java 工作流网关<br/>政策依据 / HTTP / 审计"]
    Bridge --> Graph["Python FastAPI<br/>LangGraph 条件路由"]
    Graph -->|HTTP 回调| Internal["Java 内部订单和工单接口"]
    Internal --> Tools
    Planner -->|简单请求| Agent
    Planner -->|复杂任务| Executor["Executor<br/>按计划执行"]
    Agent --> RAG["售后政策检索<br/>向量、关键词与订单规则"]
    Executor --> RAG
    Executor -->|草稿和实际工具结果| Critic["Critic<br/>独立复核"]
    Critic -->|驳回一次| Revision["Executor 修订回复"]
    Revision -->|再次复核| Critic
    Critic -->|通过或达到反思上限| Final["结构化轨迹与最终回复"]
    Agent <--> Memory["Redis 会话记忆<br/>滑动窗口与摘要"]
    Executor --> Memory
    Final --> Memory
    Agent <--> Tools["业务工具<br/>订单归属 / 政策与事务校验"]
    Executor <--> Tools
    Tools --> DB[("MySQL<br/>订单、工单、对话审计")]
    Security --> Review["客服审核工单"]
    Review --> DB
    DB --> Outbox["Outbox 发布任务"]
    Outbox --> Rabbit[("RabbitMQ")]
    Rabbit --> Inbox["通知消费者"]
    Inbox --> DB
    API --> DB
    DB --> Metrics["实时指标 API"]
    API --> Telemetry["Actuator / Micrometer"]
```

## 工程亮点

| 能力 | 设计 |
| --- | --- |
| 登录与权限 | Spring Security 管理登录会话和 CSRF。聊天、会话清理、限流与业务工具使用已登录账号的 ID，客服另有指标查看与知识库刷新权限。 |
| 流式对话 | 同步和 SSE 使用同一套 ChatClient 与系统提示。SSE 保留原始文本分片，工具 JDBC 调用在工作线程执行。 |
| Redis 记忆 | 按用户与会话分桶，TTL 为 24 小时。超过 10 条消息后保留 1 条规则摘要和最近 6 条原话。提交完整问答，清空后在途请求无法恢复旧历史。 |
| 售后长期记忆 | 在新会话查询最近一次本人售后工单及实时状态。MySQL 单独保存用户主动设置的答复格式，用户可查看和清除。 |
| 业务工具 | 支持查单、列订单、查工单和创建售后工单。先校验订单归属与售后政策，再在持有订单行锁的事务内检查并创建工单。重复的待审核申请返回原单号。 |
| 工单审核与通知 | 审核结果和 Outbox 事件同事务提交。发布任务在收到 RabbitMQ 确认后记录发送成功，消费者按事件 ID 去重并写入客户收件箱。 |
| 政策检索 | Markdown 分片通过向量与关键词联合排序，综合门槛为 0.65。默认用本地 N-gram 向量和 JSON 缓存，可配置独立的 OpenAI 兼容 Embedding 接口。政策原文仅注入当轮系统消息。 |
| 请求治理 | Redis Lua 使用服务端时钟，每个用户在滚动 60 秒内最多 15 次，超限返回 429 和 `Retry-After`。提示词护栏命中返回 403，审计只保存规则标记。 |
| 可观测性 | Actuator 暴露健康状态和 Micrometer 指标，支持 Prometheus 采集。对话审计另在 MySQL 聚合请求量、会话量、平均延迟和工具排行。 |
| 多智能体 | Planner 和 Critic 通过 Spring AI `.entity(...)` 转换 JSON 为 Java Record，并在本地校验必填字段和建单步骤。Executor 仅暴露计划中的工具，按序执行并将实际工具结果交给 Critic。反思最多一次，单独修订答复，原始问题与最终答复按会话写入 Redis。 |
| 跨语言工作流 | Java 完成限流、输入校验、政策检索和审计。Python 用 LangGraph 条件边处理建单、人工核对与咨询，通过具备服务间鉴权的 Java HTTP 接口读取订单和登记工单。 |

### 简历描述

基于 Spring AI 实现企业客服的 Plan-and-Solve 编排。以结构化计划分流简单请求与多步业务，结合售后政策和实际工具回执进行独立复核，限制单轮工具调用与反思次数，并接入 Redis 会话记忆、MySQL 事务校验和统一审计。

## Docker Compose 启动

需要 Docker Engine 与 Compose。Windows 可使用启用 WSL 2 的 Docker Desktop，镜像使用 Linux 容器。以下命令适用于 PowerShell 7。账号密码和模型密钥也可存入仓库根目录已被 Git 忽略的 `.env` 文件。

```powershell
$env:COPILOT_CUSTOMER_1001_PASSWORD = Read-Host -MaskInput 'U1001 登录密码'
$env:COPILOT_CUSTOMER_1002_PASSWORD = Read-Host -MaskInput 'U1002 登录密码'
$env:COPILOT_SUPPORT_PASSWORD = Read-Host -MaskInput 'S1001 登录密码'
$env:DEEPSEEK_API_KEY = Read-Host -MaskInput 'DeepSeek API Key'
docker compose up --build -d
docker compose ps
Invoke-RestMethod http://127.0.0.1:8080/api/health/check
```

暂时没有模型密钥时，可以省略其配置。健康检查、知识库检索和客服指标仍可用。需要模型的对话通过输入校验后返回 503。

- 应用默认发布到宿主机 `127.0.0.1:8080`。端口冲突时可设置 `APP_PORT=18080`。MySQL、Redis 和 RabbitMQ 使用 Compose 内部网络。
- MySQL 首次启动时加载初始业务表和三笔演示订单。应用启动时执行 `db/ticket-review.sql`，为新库或已有卷补齐审核记录、Outbox 和站内通知表。命名卷保存 MySQL、Redis、RabbitMQ 和知识索引的数据。
- Compose 提供本机演示密码。可通过 `MYSQL_ROOT_PASSWORD`、`MYSQL_USER` 和 `MYSQL_PASSWORD` 覆盖。首次创建 MySQL 数据卷时设置这些变量。
- RabbitMQ 的 Compose 演示账号可通过 `RABBITMQ_USER` 和 `RABBITMQ_PASSWORD` 覆盖。首次创建 RabbitMQ 数据卷时设置这些变量。
- 可选配置 `EMBEDDING_BASE_URL`、`EMBEDDING_API_KEY` 和 `EMBEDDING_MODEL` 切换向量模型。通过 `EMBEDDING_PATH` 覆盖默认的 `/v1/embeddings` 路径。

停止应用与中间件时运行 `docker compose down`。查看启动日志可运行 `docker compose logs -f app`。

## 登录与权限

启动 Java 服务后，访问 http://127.0.0.1:8080/ 并登录工作台。只为有配置密码的账号启用登录。每个账号可以使用流式对话、多智能体和 LangGraph 模式，查看自己的对话和执行轨迹。

| 账号 | 权限 |
| --- | --- |
| 客户 `U1001`、`U1002` | 对话、清空自己的会话、检索售后政策、查看自己的站内通知。订单及工单仍按登录账号校验归属。 |
| 客服 `S1001` | 使用自己的会话、检索售后政策、审核工单、查看汇总指标和按配置刷新知识库。 |
| 匿名访问者 | 登录、获取登录表单所需的 CSRF 令牌和查看服务健康状态。 |

## API 示例

以下命令以 `U1001` 登录，将 Cookie 保存到 `$copilotSession`，并使用登录后签发的 CSRF 令牌发起聊天请求。浏览器工作台会自动带上会话 Cookie 和令牌。

```powershell
$base = 'http://127.0.0.1:8080'
$loginCsrf = (Invoke-RestMethod "$base/api/auth/csrf" -SessionVariable copilotSession).data
$loginBody = @{ username = 'U1001'; password = $env:COPILOT_CUSTOMER_1001_PASSWORD }
$loginBody[$loginCsrf.parameterName] = $loginCsrf.token
Invoke-WebRequest "$base/login" -Method Post -ContentType 'application/x-www-form-urlencoded' -Body $loginBody -WebSession $copilotSession | Out-Null

$account = (Invoke-RestMethod "$base/api/auth/session" -WebSession $copilotSession).data
$csrfHeaders = @{}
$csrfHeaders[$account.csrfHeader] = $account.csrfToken
$body = @{
    sessionId = 'resume-demo-01'
    message = '请帮我查询订单 ORD-2026001 的状态'
} | ConvertTo-Json -Compress

Invoke-RestMethod "$base/api/chat" -Method Post -WebSession $copilotSession -Headers $csrfHeaders -ContentType 'application/json; charset=utf-8' -Body $body
```

所有聊天入口共用 `sessionId` 和 `message` 请求字段。即使旧客户端发送了 `userId`，也始终以登录账号为准。刷新知识库、清空记忆和退出登录同样需要 CSRF 令牌。

| 请求 | 用途 |
| --- | --- |
| `POST /api/chat/stream` | 流式返回 SSE 文本。 |
| `POST /api/chat/multi-agent` | 返回 `plan`、`review`、`reflectionTriggered`、`toolsInvoked`、`totalLatencyMs` 和 `finalReply`。简单任务沿用原链路，`review` 为 `null`。 |
| `GET /api/health/check` | 返回应用、MySQL 和 Redis 的状态。 |
| `GET /api/knowledge/search?query=专线宽带已经完成了能退款吗` | 返回政策内容、综合分、文档名和条款编号。 |
| `POST /api/knowledge/reload` | 客服重新加载受信任的 Markdown，验证成功后原子切换索引。 |
| `DELETE /api/chat/memory/resume-demo-01` | 清空登录账号在指定会话下的 Redis 记忆。 |
| `GET /api/metrics/summary` | 客服查看审计请求数、独立会话数、平均延迟和工具分布。 |
| `POST /api/feedback/{turnId}` | 客户给自己的已完成回复评价，写请求需要 CSRF。 |
| `GET /api/feedback/badcases`、`GET /api/feedback/badcases/{turnId}` | 客服查看负反馈队列和对话详情。 |
| `POST /api/feedback/badcases/{turnId}/triage`、`GET /api/feedback/badcases/{turnId}/regression` | 客服记录归因并导出政策类回归题。 |

用相同的请求体调用 `POST /api/chat/multi-agent`。示例复合请求是 `列出我名下的订单，逐笔核对能否自助退款。对符合条件的订单提交退款申请，原因是项目取消。` 该请求会登记符合条件的待审核工单。仅需演示审查流程时，可以提问 `先列出我名下的订单，再逐笔说明退款条件。`

复杂任务最多执行 32 次业务工具调用。批量判断按当前用户的订单类型与状态提取适用条款，实际建单仍在事务中逐笔校验。反思轮沿用原工具回执，不执行新操作。第二次审查仍驳回时，响应会提示人工核对，并保留实际建单回执。

## 售后长期记忆与用户画像

短期对话仍按账号和会话写入 Redis。跨会话需要接续售后时，Java 用登录账号同时校验订单归属和工单申请人，从 MySQL 查询最近 90 天内最新的一张工单。返回关联订单、问题类型和实时审核状态。例如，客户提交退款后可关闭对话，等客服审核结束，再从新会话查询同一工单的进展。

画像只保存用户明确设置的答复格式。客服业务状态由订单和工单读取，画像表只保存账号键、格式枚举和更新时间。格式指令适用于 Java 单 Agent、SSE 与多 Agent 的生成回复。普通 LangGraph 回复沿用工作流内部的格式，以下命令在四个聊天入口均可直接处理。

| 在聊天中发送 | 效果 |
| --- | --- |
| 以后请简短回答 | 保存简短答复偏好，保留必要的业务条件。 |
| 以后请分步骤回答 | 保存分步骤答复偏好。 |
| 查看我的售后画像 | 读取当前答复偏好和最近工单。 |
| 上次工单进展 | 查询本人最近工单的实时进展。 |
| 清除我的答复偏好 | 删除保存的答复偏好。 |

清空 Redis 会话只清除当前会话的上下文。后续建单仍按当轮请求、订单所有权和售后政策重新校验。

## 工单审核与站内通知

客服从待审核列表取得工单号，并提交 `APPROVED` 或 `REJECTED` 及审核原因。工单从 `OPEN` 进入终态。工单不存在时返回 404，已经审核时返回 409。审核记录包含当前客服账号、原因和时间。退款等资金操作由后续业务流程处理。

| 请求 | 权限与结果 |
| --- | --- |
| `GET /api/tickets/pending?limit=20` | 客服按创建时间读取待审核工单。 |
| `POST /api/tickets/{ticketNo}/review` | 客服提交审核，需携带登录会话和 CSRF 令牌。 |
| `GET /api/notifications?limit=20` | 客户从自己的收件箱读取审核结果，最新的通知排在前面。 |

沿用 API 示例的登录步骤，以 `S1001` 建立客服会话。下列命令审核第一张待审核工单。

```powershell
$pending = (Invoke-RestMethod "$base/api/tickets/pending" -WebSession $copilotSession).data
$ticketNo = $pending[0].ticketNo
$review = @{ decision = 'APPROVED'; reason = '已核对订单和售后政策' } | ConvertTo-Json -Compress
Invoke-RestMethod "$base/api/tickets/$ticketNo/review" -Method Post -WebSession $copilotSession -Headers $csrfHeaders -ContentType 'application/json; charset=utf-8' -Body $review
```

使用工单所属的客户账号登录后，可调用 `GET /api/notifications` 查看异步到达的审核结果。

工单状态、审核记录和 Outbox 写入同一 MySQL 事务。发布暂时失败时，Outbox 保留事件并退避重试。消费者以事件 ID 为唯一键写入站内通知，收到重复消息时只保留一条。消费失败最多处理 3 次，耗尽后进入 `copilot.ticket.notifications.dlq`。

### 内部建单请求重试

`POST /api/internal/tickets` 需要服务间 Bearer 凭据，并支持可选的 `Idempotency-Key`。键按 `userId` 隔离，长度为 1 至 128 字符，允许 ASCII 字母、数字和 `.`、`_`、`:`、`-`。格式无效时返回 HTTP 400。创建工单或复用待审核工单成功时，服务在同一 MySQL 事务内保存原回执。业务拒绝时释放该键。同一用户使用相同键重试同一订单、类型和原因时，即使工单已经审核，仍返回原回执。原因的首尾空白会被去除，使用已绑定的键提交不同参数时返回 HTTP 409。省略请求头时沿用待审核工单防重。

沿用 API 示例中的 `$base`，并在终端设置与 Java 服务相同的 `COPILOT_LANGGRAPH_TOKEN`。首次调用前生成键，响应超时后复用同一个 `$ticketRequest` 执行最后一行。

```powershell
$ticketRequest = @{
    Uri = "$base/api/internal/tickets"
    Method = 'Post'
    Headers = @{ Authorization = "Bearer $env:COPILOT_LANGGRAPH_TOKEN"; 'Idempotency-Key' = [guid]::NewGuid().ToString() }
    ContentType = 'application/json; charset=utf-8'
    Body = @{ userId = 'U1001'; orderNo = 'ORD-2026001'; ticketType = 'REFUND'; reason = '项目取消' } | ConvertTo-Json -Compress
}
Invoke-RestMethod @ticketRequest
```

## Java 与 Python 工作流联调

`POST /api/chat/langgraph` 接收和普通聊天相同的请求体。Java 将售后政策转发给 Python，Python 的 LangGraph 执行 `fetch_orders → analyze_policy`，再沿条件边进入事务建单、人工核对或咨询答复，返回 `route_taken`、`node_trace`、`final_reply` 和可选的 `human_review`。审计记录包含 `LangGraph:AUTO_TICKET`、`LangGraph:HUMAN_ESCALATION` 或 `LangGraph:INFO_ONLY`。

LangGraph 建单会把 `Idempotency-Key` 从聊天请求传到 Python，再由 Python 原样带到 Java 建单回调。工作台为新操作生成键。发生请求失败或接收中断后，可以点击该条回复的「恢复问题到输入框」，用原内容重新发送以复用原键。API 调用方可为每次新操作生成一个 UUID，并在同一次操作的重试中发送相同请求头。省略该头时，Python 为本次工作流执行生成新键。

1. 准备正在运行的 MySQL 和 Redis。为本地联调生成随机字符串，在 Java 与 Python 两个终端分别设置相同的 `COPILOT_LANGGRAPH_TOKEN`。
2. 在仓库根目录用 JDK 21 运行 `mvn spring-boot:run`。Java 默认监听 `127.0.0.1:8080`，通过 `LANGGRAPH_BASE_URL` 指向 Python。
3. 在另一个终端进入 `python-langgraph-service`，以 Python 3.12 创建独立环境并启动服务。

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m pytest -v
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8090
```

Python 默认使用 `LANGGRAPH_MODE=mock`，可在没有模型密钥时联调真实 Java 业务回调。需要模型推理时，在 Python 终端设置 `LANGGRAPH_MODE=live` 和 `DEEPSEEK_API_KEY`。若 Java 改用其他端口，同时在 Python 终端设置 `JAVA_COPILOT_URL`。两个服务互访时发送 Bearer 凭据，Python 的 `GET /health` 可直接检查服务状态。

沿用 API 示例中 `U1001` 的登录会话和 CSRF 令牌。下列命令会为待发货云服务器登记退款工单，重复提交返回原待审核工单号。

```powershell
$body = @{
    sessionId = 'langgraph-demo-01'
    message = '请为订单 ORD-2026001 申请退款，原因是项目取消。'
} | ConvertTo-Json -Compress
Invoke-RestMethod "$base/api/chat/langgraph" -Method Post -WebSession $copilotSession -Headers $csrfHeaders -ContentType 'application/json; charset=utf-8' -Body $body
```

自动建单入口识别包含单个订单编号、明确申请类型和原因的请求。专线订单、实付金额达到 5000 元的订单、政策依据不足和 Java 拒绝的申请都会生成 `DRAFT` 人工交接草稿。草稿作为接口返回内容，用户可交给人工客服核对。订单归属、金额、政策和重复待审核工单在 Java 写入事务内复核。

在 Compose 中，修改 `src/main/resources/docs/after_sales_policy.md` 后，使用客服账号调用刷新接口。启动时配置 `KNOWLEDGE_RELOAD_TOKEN`，调用时通过 `X-Knowledge-Reload-Token` 传入同一个值。原生应用可设置 `KNOWLEDGE_POLICY_LOCATION=file:...` 指向外部文件。未配置刷新令牌时，客服仅可通过回环地址调用刷新。

指标基于 MySQL 审计记录，包含通过入口检查的对话和 403 护栏拒绝记录。429 在 Redis 拦截，避免用超限流量放大 MySQL 写入。会话按 `(userId, sessionId)` 去重，工具排行按请求拆分工具名后计数。

## 监控与固定响应压测

`GET /actuator/health` 公开应用健康状态。客服账号可以访问 `GET /actuator/metrics`、单个指标的查询路径和 `GET /actuator/prometheus`。Micrometer 的 `http.server.requests` 可按 HTTP 方法、路由模板和状态码查看次数与延迟。Prometheus 暴露请求延迟直方图。

| 指标 | 记录内容 |
| --- | --- |
| `copilot.ticket.create` | 内部建单处理时长，按 `created`、`existing`、`rejected` 和 `error` 统计。 |
| `copilot.chat.sse.first.payload` | SSE 控制器开始处理到应用产出第一段非空文本的时长。 |
| `copilot.ticket.outbox.pending` | MySQL 中尚未标记为发布成功的工单通知事件数，包含等待退避重试的事件。 |
| `copilot.ticket.outbox.oldest.pending.age` | 最早一条未发布事件从创建到采集时的等待时间。积压为空时为 0。 |

Prometheus 对应 `copilot_ticket_outbox_pending` 和 `copilot_ticket_outbox_oldest_pending_age_seconds`。每个应用实例读取同一个 MySQL Outbox 时，可用 `max` 汇总同一个库的指标。

### 测量口径

- 建单使用带服务间 Bearer 凭据的 `POST /api/internal/tickets`。每次提交使用独立的待发货订单。成功建单的 HTTP 请求时长计入 P95，HTTP 状态不为 200 或业务结果不为 `CREATED` 均计入错误率。
- 聊天使用 `POST /api/chat/stream`，走客户登录、CSRF、Redis 限流和真实 Spring AI HTTP 调用。k6 驱动 Chromium 从发起 `fetch` 开始计时，到收到第一条完整的非空 `data:` 事件为止。脚本校验整个固定回复。
- 本地模型替身发送三段固定文本。第一段在 50 ms 后发送，后两段各间隔 25 ms。两种负载顺序运行，登录和预热不计入实测样本。

### 实测结果

2026-11-29 16:49（北京时间）在 Windows 11 x64（Build 26200）单机运行。CPU 为 Intel Core i7-11800H（8 核 16 线程），物理内存约 15.7 GiB。应用使用 Corretto 21.0.13.1 和默认 JVM、HikariCP 配置，直连同机的 MySQL 8.0.45、Redis 7.4.8（Windows 版）与 RabbitMQ 4.3.8。固定模型使用 Node.js 24.16.0，负载使用 k6 2.3.0，SSE 客户端使用无头 Edge 158.0.4370.45。请求均走本机回环。

| 场景 | 并发 VU | 预热请求 | 正式样本 | P50 | P95 | 错误率 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 新建工单 | 20 | 50 | 1,000 | 21.62 ms | **47.15 ms** | **0.00%**（0/1,000） |
| 聊天 SSE 首条数据 | 2 | 4 | 24 | 106.50 ms | **108.29 ms** | **0.00%**（0/24） |

建单正式阶段持续约 1.42 秒，每个 VU 提交 50 次。SSE 每个 VU 对应一个客户账号，各发送 2 次预热和 12 次正式请求，合计 14 次，处于 Redis 每用户每 60 秒 15 次的限额内。MySQL 实际保存了 1,050 张工单，模型替身实际收到 28 次流式调用，两项计数都包含预热。Actuator 健康状态为 `UP`，Prometheus 中的建单与 SSE 计数也分别是 1,050 和 28。

### 复现

1. 准备隔离的 MySQL、Redis 和 RabbitMQ。按照本机开发步骤初始化 MySQL，再向该库执行 `benchmarks/seed-orders.sql`。每次复测使用尚未对样例订单建单的库或快照。
2. 在一个终端运行 `node benchmarks/fixed-model.mjs`。启动 Java 应用的终端设置 `SPRING_AI_OPENAI_BASE_URL=http://127.0.0.1:18081` 和占位值 `DEEPSEEK_API_KEY=benchmark-stub`，并配置两个客户账号的密码及 `COPILOT_LANGGRAPH_TOKEN`。运行 k6 的终端使用相同的账号密码和 Bearer 凭据，并通过 `BASE_URL` 指向 Java 服务。
3. 从仓库根目录运行下列命令。若 k6 无法自动找到 Chromium，请将 `K6_BROWSER_EXECUTABLE_PATH` 指向 Edge 或 Chrome 的可执行文件。

```powershell
k6 run -e TICKET_VUS=5 -e TICKET_ITERATIONS=10 -e TICKET_ORDER_OFFSET=0 benchmarks/tickets.js
k6 run -e SUMMARY_PATH=target/k6-tickets.json benchmarks/tickets.js
k6 run -e SUMMARY_PATH=target/k6-chat-sse.json benchmarks/chat-sse.js
```

## 热点订单建单压测

使用同一 Java 实例的 `POST /api/internal/tickets` 对比独立订单和单个热点订单。两个场景都由 k6 每波并发发出 20 个请求，共 90 波，目标波间隔 500 毫秒。先运行热点组，再运行独立组；每组前使用额外的 100 个不同订单预热。正式订单起始都没有工单，请求使用相同的客户和工单类型，并省略 `Idempotency-Key`，以走订单行锁和待审核工单防重路径。 [k6 批量并发](https://grafana.com/docs/k6/latest/javascript-api/k6-http/batch/)

P95 以成功响应的 k6 HTTP 耗时计算。MySQL 行锁等待次数和累计等待毫秒分别取 `Innodb_row_lock_waits`、`Innodb_row_lock_time` 的组内前后差。计数来自独立 MySQL 实例，采样窗口覆盖正式请求开始到全部响应完成。工单数来自每组结束后的 MySQL 查询。 [MySQL 状态变量](https://dev.mysql.com/doc/refman/8.0/en/server-status-variables.html#statvar_Innodb_row_lock_time)

### 实测结果

2026-12-03 10:22（北京时间），在 Windows 11 单机上使用 Corretto 21.0.13.1、默认 HikariCP、MySQL 8.0.45、Redis 7.4.8、RabbitMQ 4.3.8 和 k6 2.3.0。CPU 为 i7-11800H（8 核 16 线程），内存约 15.7 GiB，请求走本机回环。

| 场景 | 时长 | 请求数 | P95 | 行锁等待次数 | 累计行锁等待 | `CREATED` / `EXISTING` | 实际工单数 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 独立订单 | 45.05 s | 1,800 | 20.54 ms | 2 | 7 ms | 1,800 / 0 | 1,800 |
| 同一热点订单 | 45.05 s | 1,800 | 27.08 ms | 1,710 | 11,446 ms | 1 / 1,799 | 1 |

两组均为零错误，全部 90 波都在目标波间隔内完成。热点组所有响应返回同一个工单号，数据库中该订单只有一张 `OPEN` 工单。热点组出现了更多行锁等待，P95 增加 6.54 毫秒。两组的延迟还包含各自的业务路径，独立组逐单创建，热点组从首波开始主要复用已有工单。

### 复现

将 Java 服务和脚本的 `-MySqlPort` 指向同一个隔离 MySQL 实例。先执行 `src/main/resources/db/init.sql` 再启动 Java，设置回环访问地址、`COPILOT_LANGGRAPH_TOKEN` 和 MySQL 连接环境。脚本为新库导入测试订单，发现该库已有 `ORD-CONT` 工单时会退出。端口和可执行文件路径可按实际环境指定，MySQL 客户端通过常规客户端配置或 `MYSQL_PWD` 读取凭据。

```powershell
./benchmarks/run-ticket-contention.ps1 -BaseUrl http://127.0.0.1:38083 -MySqlPort 35717 -MySqlUser root
```

`target/ticket-contention/report.json` 保存工单计数、锁等待快照和汇总，同目录保留各轮 k6 原始摘要。

## 售后政策检索对照评测

默认知识库有 25 个售后政策分片，覆盖云服务与软件订阅（9 条）、智能硬件（9 条）和企业专线（7 条）。新增条款为演示政策，供咨询检索引用。可执行的 7 条建单规则由事务服务单独校验。

[`evals/rag-retrieval-cases.json`](evals/rag-retrieval-cases.json) 包含 40 个手工标注问题，覆盖全部 25 个条款。12 题用于校准（8 题可回答、4 题无答案），28 题用于独立测试（22 题可回答、6 题无答案，标到 18 个不同条款）。问题涵盖直接提问、同义改写、相似条款区分和知识库没有依据的场景。3 道测试题各需同时检出两个条款。

- **纯关键词**按查询中出现在条款标题和正文里的字符二元组比例排序。阈值在校准集上从 0.05 到 1.00 按 0.05 步长选择，以可回答题 Hit@2 与无答案题正确返回空集的比例等权计分，并列时选择较高的阈值。本次选中 0.25。
- **现有混合检索**直接调用生产代码的政策搜索，使用默认本地 N-gram 向量、向量 Top 5、关键词与产品、动作、状态和数值特征，保持综合门槛 0.65。两种方案使用同一语料和产品类别过滤，最多各返回两条。评测仅衡量政策检索，完全离线运行。

### 独立测试结果

| 指标 | 纯关键词 | 现有混合检索 |
| --- | ---: | ---: |
| 首条正确（Hit@1） | 9/22（40.9%） | 12/22（54.5%） |
| 前两条至少有一条正确（Hit@2） | 9/22（40.9%） | 13/22（59.1%） |
| 可回答题平均条款召回率（Recall@2） | 40.9% | 59.1% |
| 双条款题完整检出 | 0/3 | 1/3 |
| 无答案题误返回条款 | 2/6 | 3/6 |

混合检索在本轮多命中 4 道可回答题，同时多误返回 1 道无答案题。双条款题 `T18` 同时问开通后退款与中断补偿，混合检索检出了两条政策。无答案题 `T28` 问加密快照的 KMS 密钥规格，混合检索返回了快照恢复条款，该条款只说明保留状态与恢复条件。结果适用于这批合成问题和默认本地向量配置。

使用 JDK 21 和 Maven 复现：

```powershell
mvn -B '-Dtest=RagRetrievalEvaluationTest' test
```

逐题标注、检索结果、得分和汇总写入 `target/rag-retrieval-eval.json`。

## RAG 证据不足时的人工核验

生产混合检索按相关度和业务特征打分，取前两条作为候选。进入回答前，Java 识别问句中明确要求核验的条件，例如退款到账时间、办结时限、费用计算、所需材料和技术规格。每个带关键条件的问题片段需要有一条候选政策同时覆盖这些条件。例如，客户经理在 24 小时内线下核实的条款可以回答核实时限，办结时限需要对应的政策依据。

证据不足时，同步聊天和 SSE 直接返回人工客服核验指引，跳过模型和业务工具。多 Agent 保留已生成的计划并跳过执行和复核。LangGraph 返回人工核验草稿，咨询证据通过 `consultation_policy` 单独传输，建单仍使用 `rag_policy` 和原有订单规则。知识搜索接口对证据不足的问题返回空列表。

### 首轮证据检查对照

对照使用相同的 25 条政策和默认本地 N-gram 向量，比较原混合检索与启用证据检查后的检索。36 题开发集和 30 题验证集用于检查规则，另用一批独立标注的 24 题作为最终保留集。无答案误返回以该题是否返回任何政策条款计数。可回答题 Hit@2 以结果是否包含至少一条标注条款计数。

| 最终保留集指标 | 原混合检索 | 加证据检查 |
| --- | ---: | ---: |
| 无答案题误返回 | 9/12（75.0%） | 7/12（58.3%） |
| 近邻无答案题误返回 | 9/10 | 7/10 |
| 可回答题首条命中（Hit@1） | 11/12 | 11/12 |
| 可回答题前两条命中（Hit@2） | 12/12 | 12/12 |

`F15` 询问预约改期后在哪个页面撤销，原检索只返回说明如何改期的条款，证据检查改为人工核验。第一轮仍误返回了 `F13`，它询问退款门槛中的 10 GB 是否计入内网传输和公网出流量。下面的反馈回放继续验证了这条策略的修复。

使用 JDK 21 运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest' test`。测试在 `target/` 下写出开发集、验证集、保留集与盲测的逐题报告。`rag-evidence-eval.json` 对应保留集。上一节的关键词与混合检索对照保持原始排序口径。

## 售后业务持续评测

业务评测用相近的对照问题区分易混淆的边界。咨询题沿用独立标注的 24 题保留集，按门槛与前置条件、相似政策、双条款、关键条件缺失和超出政策范围归类。建单边界题只改变少量业务事实，例如金额从 4,999.99 元变为 5,000 元，或同一企业专线订单从退款变为投诉，分别核对政策许可和是否进入人工流程。

可回答题要求完整检出标注条款，双条款题只命中一条会记为未通过。无答案题要求返回空证据，建单边界要求策略结果与人工路由同时符合标签。当前保留集的已知误返回豁免列表为空。保留集、可回答对照题、反馈题或建单边界出现失误都会使评测失败。GitHub Actions 在推送和 PR 上随 Maven 测试运行评测，并在任务摘要中展示分组结果。

```powershell
mvn -B '-Dtest=BusinessPolicyEvaluationTest,RagEvidenceEvaluationTest,PolicyEvidenceCheckTest' test
mvn -B '-Dtest=BusinessPolicyEvaluationTest' '-Deval.feedbackCases=target/exported-feedback.json' test
```

第二条命令用客服导出的文件替换本轮反馈题输入。将导出文件保存为示例路径，或把路径改成对应文件的实际位置。两种运行方式都检查固定保留集、可回答对照题和订单边界题，并将逐题结果写入 `target/business-policy-eval.json`，将分组摘要写入 `target/business-policy-eval.md`。

### 六道误返回的归因与复跑

六道题原本都检到了相关政策，误返回发生在证据检查阶段。逐题确认了缺失条件后，为每道题标注两道 [可回答对照题](evals/after-sales-answerable-contrasts.json)。对照题沿用相似业务背景，改问政策明确规定的内容。先用提交 `2bd8af0` 的证据规则跑基线，再使用同一批标签、同一份 25 条政策和同一个本地 N-gram 向量配置复跑。逐题核对了进入证据检查前的候选条款及排序。

| 用例 | 修复前返回的条款 | 缺失条件与修复 | 可回答对照 |
| --- | --- | --- | --- |
| `F14` | `CLOUD-SUBSCRIPTION-DOWNGRADE` | 下周期生效是生效时间，题目问的是提交申请的截止时间。要求条款明确规定提交提前量或截止日期。 | `C14A/B` 新规格何时生效、当期配置和权益保留到何时 |
| `F16` | `CLOUD-SUBSCRIPTION-INVOICE` | 开票条件、金额与邮箱资料缺少下载链接有效期。要求链接本身有明确的保留期限或有效性说明。 | `C16A/B` 企业开票资料、开票金额依据 |
| `F18` | `HARDWARE-OUT-OF-WARRANTY` | 检测、报价和安排维修缺少付费维修后的免费返修期限。要求条款给出维修后的保障期限，或明确说明不提供免费返修。 | `C18A/B` 确认报价顺序、凭寄件单号查询进度 |
| `F19` | `HARDWARE-RETURN`、`HARDWARE-GIFT-RETURN` | 退货资格和赠品随退缺少剩余月供、分期合同的处置规则。只有问题涉及停扣、继续还款或合同处理时才检查分期处置依据。 | `C19A/B` 保留分期付款背景，分别询问退换货资格、赠品是否随主商品寄回 |
| `F20` | `DEDICATED-ADDRESS-RELOCATION` | 迁址资料、勘察与预计方案缺少新旧址同时接入的约定。要求证据覆盖两处地址的并行网络接入。 | `C20A/B` 填写哪个地址、何时告知迁移方案 |
| `F21` | `DEDICATED-SPEED-TEST`、`DEDICATED-CHANGE-BANDWIDTH` | 有线直连和记录测试时点缺少测速服务器和单次持续时长。独立检查端点和时长，两项都问时须同时有依据。 | `C21A/B` 测速终端连接方式、需要保存的测试记录 |

| 复跑指标 | 修复前 | 修复后 |
| --- | ---: | ---: |
| 24 题保留集的无答案误返回率 | 6/12（50.0%） | 0/12（0.0%） |
| 保留集可回答题 Hit@1 | 11/12 | 11/12 |
| 保留集可回答题 Hit@2 | 12/12 | 12/12 |
| 新增可回答对照题完整检出 Top 2 | 12/12 | 12/12 |
| 原开发、验证及保留集可回答题合计 Hit@2 | 42/45 | 42/45 |

修复后，6 道题都返回空证据并走人工核验。订单边界通过 7/7，已收录反馈回归通过 1/1。该轮结束时，开发集和验证集分别还有 2/18、4/15 道无答案题误返回。这 6 道保留集题已用于规则修复，也纳入后续回归门禁。

### 开发集与验证集的误返回修复及盲测

继续逐题检查开发集和验证集的六次误返回。退款到账要求时间直接修饰实际到账事件，余额折算要求写明计价依据。对转让、盖章、变更地址和撤回等条件，增加有明确问法边界的识别，涵盖「能……吗」「需要……吗」和「可否」。候选排序、政策原文及标签保持一致。

| 用例 | 修复前返回的条款 | 归因与修复 |
| --- | --- | --- |
| `E19` | `CLOUD-PENDING-REFUND`、`CLOUD-ACTIVE-REFUND` | 「转入账户余额」中的「入账」被误认为信用卡入账，附近的 5 天退款资格期限也被误用。到账证据现在要求明确的到账事件及其时长。 |
| `E22` | `CLOUD-SLA-CREDIT` | 「能转给其他公司账号用吗」绕过了额度转让检查。资格审核条款缺少跨账号使用依据。 |
| `H16` | `CLOUD-PENDING-REFUND`、`CLOUD-ACTIVE-REFUND` | 「需要提交盖章申请书吗」绕过了材料检查。原路退款条款缺少提交盖章材料的要求。 |
| `H17` | `CLOUD-ACTIVE-REFUND` | 「按折扣后付款额计算」中的价格词与问法重叠，原规则未识别计价基准。账户余额只说明折算去向，现在需要明确按标价、实付价等何种依据计算。 |
| `H22` | `HARDWARE-MISSING-PARTS`、`HARDWARE-SERIAL-MISMATCH` | 「能寄往与原订单不同的地址吗」绕过了改址检查。补发与序列号核对条款缺少变更收货地址的依据。 |
| `H23` | `HARDWARE-REPAIR-TRACKING`、`HARDWARE-DEAD-ON-ARRIVAL` | 「可否申请撤回寄修」未被识别为撤回条件。进度与检测条款缺少中途停止寄修的规定。 |

[盲测集](evals/rag-evidence-blind-cases.json) 由只阅读政策原文的独立子任务标注，共 24 题，含 12 道可回答、9 道近邻无答案和 3 道超出政策范围的问题。规则定稿后才读取已封存的题目。按标准化文本核对，这批题与现有 195 条标注文本没有重复。用同一评测类、同一份试题和默认本地 N-gram 向量比较 `f2827ec` 与修复版，逐题检查候选和返回条款。

| 指标 | `f2827ec` | 修复后 |
| --- | ---: | ---: |
| 开发集无答案误返回 | 2/18（11.1%） | 0/18（0.0%） |
| 验证集无答案误返回 | 4/15（26.7%） | 0/15（0.0%） |
| 保留集无答案误返回 | 0/12（0.0%） | 0/12（0.0%） |
| 原三集可回答 Hit@1 / Hit@2 | 41/45 / 42/45 | 41/45 / 42/45 |
| 盲测无答案误返回 | 4/12（33.3%） | 4/12（33.3%） |
| 盲测可回答 Hit@1 / Hit@2 | 10/12 / 10/12 | 10/12 / 10/12 |
| 盲测可回答完整检出 Top 2 | 10/12 | 10/12 |

盲测逐题结果一致。误返回题为 `BL02`、`BL04`、`BL10`、`BL15`，未命中可回答题为 `BL03`、`BL13`。原三套标注集的无答案误返回门禁均设为零，Hit@1 和 Hit@2 保留旧版下限。

运行以下命令可单独生成 `target/rag-evidence-blind-eval.json`。复现这段历史对比时，在 `f2827ec` 的工作树中使用 `a2bc6c2` 中的评测类和试题文件。

```powershell
mvn -B '-Dtest=RagEvidenceEvaluationTest#reportsBlindDataset' test
```

### 首批盲测的六道修复及独立复测

首批盲测有四道题检到了相关条款后误返回，另外两道可回答题在候选阶段就返回空列表。本轮更新了证据条件，并让检索从用户的业务描述识别产品简称。已查到的本人订单产品类别优先，其次是问题中的明确产品名。只有这两项都缺失时才结合业务线索推断产品类别，检索阈值仍为 0.65。

| 用例 | 原因 | 修复与结果 |
| --- | --- | --- |
| `BL02` | 关闭自动续订的条款允许到期前手动续费，缺少首年七折能否沿用的依据。以前的金额和时间规则没抓到优惠沿用。 | 检查续费优惠是否明确延续或失效。证据检查后返回空。 |
| `BL03` | 用户用「套件」指代硬件，产品类别未被识别，有效条款的分数低于门槛。 | 用签收、包装及激活等实物订单线索识别硬件。Top 2 同时检出 `HARDWARE-RETURN` 和 `HARDWARE-GIFT-RETURN`。 |
| `BL04` | 专线停用条款只写设备交回和凭证，押金退款是另一个有独立时间要求的动作。 | 要求押金退款时间直接描述退款动作，已完成的设备归还不会触发归还时限检查。证据检查后返回空。 |
| `BL10` | 快照保留和确认备用备份的条款缺少恢复点或数据丢失时长，旧规则没有检查这项条件。 | 要求明确的恢复点目标、数据丢失上限或零丢失条款。证据检查后返回空。 |
| `BL13` | 用户用「云服务」指代续费产品，产品类别未被识别。普通聊天也缺少独立的续费对账意图识别。 | 用续费与扣款、账单、流水等线索识别云服务对账。`CLOUD-RENEWAL-DUPLICATE-CHARGE` 排在第一位，普通聊天也检出该条款。 |
| `BL15` | 用户问改期是否收费。旧规则主要识别金额问题，返回的施工改期条款只写申请流程。 | 将是否收费单独作为证据条件，要求明确的改期收费或免收条款。证据检查后返回空。 |

召回扩展让 `BL17` 和 `BL20` 也能检到相关条款。补充付款卡退款时效与快递费的证据条件后，这两道题仍正确返回空。首批盲测现已纳入固定回归，要求全部无答案题返回空且可回答题在 Top 2 完整检出标注条款。

[第二批盲测](evals/rag-evidence-blind-retest-cases.json) 共 30 题，含 15 道可回答、12 道近邻无答案和 3 道超出政策范围的问题。标注者只读政策原文。生产规则和评测代码定稿后才读取封存题目，按标准化文本核对，与此前 219 条题目没有重复。用同一批标签、同一份政策和相同的本地向量配置，对 `a2bc6c2` 与修复版复测。

| 指标 | `a2bc6c2` | 修复后 |
| --- | ---: | ---: |
| 首批盲测无答案误返回 | 4/12（33.3%） | 0/12（0.0%） |
| 首批盲测可回答完整检出 Top 2 | 10/12 | 12/12 |
| 原开发、验证和保留集合计无答案误返回 | 0/45 | 0/45 |
| 原三集可回答题 Hit@1 / Hit@2 | 41/45 / 42/45 | 42/45 / 43/45 |
| 第二批盲测无答案误返回 | 1/15（6.7%） | 1/15（6.7%） |
| 第二批盲测可回答题 Hit@2 / 完整检出 Top 2 | 9/15 / 9/15 | 9/15 / 9/15 |

原有套件逐题无回退。续费对账用例 `E05` 新命中，关键词与混合检索的旧对照指标一致。第二批盲测的最终指标也一致。误返回题为 `NB11`，其余 6 个未命中的可回答题在候选阶段就返回空列表。

复现上表的历史对照时，在 `a2bc6c2` 和 `951a8ad` 的工作树中使用 `951a8ad` 的评测类与试题文件，运行下列命令。逐题报告写入 `target/rag-evidence-blind-retest-eval.json`。

```powershell
mvn -B '-Dtest=RagEvidenceEvaluationTest#reportsIndependentBlindRetest' test
```

### 第二批盲测的七道修复及第三批盲测

第二批盲测有六道答题未进入候选阶段，一道检到了相关条款但缺少所问条件。混合检索首轮无候选时，补召回要求查询与同产品类别的条款命中同一业务主题的多组线索，之后仍经过 0.65 置信度门槛和证据检查。已核实的订单产品类别优先，首轮已有候选时沿用原排序。

| 用例 | 逐题归因 | 修复与返回结果 |
| --- | --- | --- |
| `NB05` | 问题只称「设备」，并用「换一台」表达换货。签收、包装完好和未激活的信息分散在长句中，原排序分数未过门槛。 | 联合实物签收、退换动作和包装或激活线索，召回 `HARDWARE-RETURN`。 |
| `NB11` | `CLOUD-ACTIVE-REFUND` 只规定余期折入账户余额。「折算时按……日单价还是……日单价」没有触发旧计价检查。 | 折算日单价需要有直接对应退款或退款余额的计价依据。条款未提供依据，转人工核验。 |
| `NB13` | 用户称「开发板」，以包装清单写有适配器但盒中没有来描述缺件。产品别称和缺件表述未形成足够相关度。 | 用开箱或装箱、配件名称和实际缺件的组合召回 `HARDWARE-MISSING-PARTS`。 |
| `NB14` | 产品明确，用户把「重复扣款」表述成银行流水出现两条支付记录。原排序未把这组线索当作续费重复扣款。 | 联合续费与重复支付或多笔交易的线索，召回 `CLOUD-RENEWAL-DUPLICATE-CHARGE`。 |
| `NB16` | 「连不上网」「告警灯」与条款用词不同，首轮没有候选。补召回后，「打报修电话前」还将报修资料问题误识别为询问客服电话。 | 以断网和故障报修线索召回 `DEDICATED-OUTAGE-REPORT`，区分报修前准备资料与查询联系方式。 |
| `NB21` | 用户只提「磁盘快照」，未写云产品名。可用与过期的状态对比不足以通过原排序门槛。 | 以快照结合恢复、保留状态或备份线索召回 `CLOUD-SNAPSHOT-RECOVERY`。 |
| `NB26` | 「套装」「主商品」「实物赠品」没有触发原产品映射，赠品退回条款未达到候选门槛。 | 联合整套或主商品、赠品和退回动作，召回 `HARDWARE-GIFT-RETURN`。 |

首批盲测的 `BL12` 也因补召回检到了普通退换货条款。跨型号换货和补差价分别核对政策依据，`BL12` 仍返回空，普通换货资格题 `NB05` 仍有证据。第二批题已加入持续评测门禁，要求 15 道无答案题全部返回空，15 道可回答题首位命中并在 Top 2 完整检出标注条款。

第三批由独立标注者根据政策原文编写 30 道题，含 15 道可回答、12 道近邻无答案和 3 道超出政策范围的题。其中 3 道可回答题各需要两条政策。生产规则和评测代码定稿后才解封。标准化后，题面与此前 249 条标注的首轮问题及 4 条追问均无重复。对 `951a8ad` 和修复版使用相同的政策、默认本地 N-gram 向量及评测代码，按证据检查后的结果统计。[第三批盲测题与标注](evals/rag-evidence-blind-round3-cases.json)

| 指标 | `951a8ad` | 修复后 |
| --- | ---: | ---: |
| 原开发、验证和保留集无答案误返回 | 0/45 | 0/45 |
| 原开发、验证和保留集可回答 Hit@1 / Hit@2 | 42/45 / 43/45 | 42/45 / 43/45 |
| 首批盲测无答案误返回 / 可回答完整检出 Top 2 | 0/12 / 12/12 | 0/12 / 12/12 |
| 第二批盲测无答案误返回 | 1/15（6.7%） | 0/15（0.0%） |
| 第二批盲测可回答 Hit@2 / 完整检出 Top 2 | 9/15 / 9/15 | 15/15 / 15/15 |
| 第三批盲测无答案误返回 | 9/15（60.0%） | 9/15（60.0%） |
| 第三批盲测近邻无答案误返回 | 9/12（75.0%） | 9/12（75.0%） |
| 第三批盲测可回答 Hit@1 / Hit@2 | 12/15 / 12/15（80.0%） | 13/15 / 13/15（86.7%） |
| 第三批盲测可回答完整检出 Top 2 | 11/15（73.3%） | 11/15（73.3%） |

第三批的 `RC13` 新命中断网报障条款，仍缺测速条款，因此 Hit@2 提高 6.7 个百分点，完整证据命中率持平。另有 `RC03` 和 `RC08` 未命中、`RC10` 只检出一条标注条款。9 道误返回均为近邻无答案题，原有评测逐题没有回退，旧关键词与混合检索对照指标保持一致，业务评测的工作流边界 7/7 通过。

运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest' test` 复跑当前版本。第二、第三批逐题报告分别写入 `target/rag-evidence-blind-retest-eval.json` 和 `target/rag-evidence-blind-round3-eval.json`。复现上表的第三批历史基线时，在 `951a8ad` 的工作树中复制 `1f5c1a8` 的第三批试题和评测类，运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest#reportsThirdBlindDataset' test`。

### 第三批盲测的十三道修复及第四批盲测

第三批盲测的 13 道失败题来自三个阶段。9 道无答案题检到了主题相关条款，条款缺少所问属性。两道可回答题分别因无候选和证据误拒而失分，另有两道双条款题只检出一条。

正常候选保留原有排序。问题命中多个业务主题且 Top 2 仍有空位时，只给已识别但还无候选支持的主题补召回。新增候选仍受产品范围和 0.65 阈值约束。证据校验区分条款写明的时限与用户提出的假设，问题明确引用了时长时，核对该时长对应的动作和执行者。

| 用例 | 原因 | 修复与返回结果 |
| --- | --- | --- |
| `RC02` | 快照条款只说明何时可用于恢复，缺少写入新盘或覆盖旧盘的规则。 | 单独核验恢复目标和覆盖行为。缺证据时转人工。 |
| `RC03` | 「准备写成 24 小时内到账」是用户转述的预期，旧规则将其识别成到账时限问题，拒绝了本可回答的完工专线条款。 | 按实际疑问核验时限对应的动作和执行者，返回 `DEDICATED-COMPLETED`。 |
| `RC05` | 普通退换货和整套赠品条款都未规定套装内单个组件的部分退款，旧条件未要求拆分规则。 | 核验组件单退和拆分退款的适用性。缺证据时转人工。 |
| `RC07` | 旧条件放行了测速准备和记录结果的条款，未核验多次测速应取什么值。 | 单独核验平均值、最高值等汇总口径。缺证据时转人工。 |
| `RC08` | 「第一次上电没反应」和「首启故障」未让首次通电故障条款进入候选集。 | 结合首次通电、启动异常和硬件线索补召回 `HARDWARE-DEAD-ON-ARRIVAL`。 |
| `RC10` | 两项预约合在一个问题中，首轮只检到云服务器迁移，漏掉仍未进场的专线施工。 | 为未覆盖的施工改期主题补召回，返回 `CLOUD-MIGRATION-REBOOK` 和 `DEDICATED-PREINSTALL-RESCHEDULE`。 |
| `RC12` | 关闭自动续订的条款说明后续扣款结果，未规定操作至少提前几小时。 | 单独核验关闭自动续订的截止条件。缺证据时转人工。 |
| `RC13` | 两条线路的断网报障和弱速复核合在一问，原召回仅覆盖断网分支。 | 为弱速复核补召回 `DEDICATED-SPEED-TEST`，与 `DEDICATED-OUTAGE-REPORT` 一起返回。 |
| `RC18` | 完工专线条款说明 24 小时内处理，未定义提交、受理或派单哪个时点起算。 | 单独核验时限起算事件。缺证据时转人工。 |
| `RC19` | 客服会通知重复入账核对结果，条款未承诺提供带电子公章的凭证。 | 要求盖章动作与所问的核对凭证有直接关联。缺证据时转人工。 |
| `RC22` | 迁址条款只说明资源核对，未规定能否把预付款从一条专线转给另一条。 | 单独核验预付款跨合同划转。缺证据时转人工。 |
| `RC27` | 退款原路退回的规定没有覆盖原银行卡注销后的备用收款账户。 | 要求明确的退款失败后改用其他收款账户的政策。缺证据时转人工。 |
| `RC30` | 租借设备条款要求按清单归还，未规定异地归还或可受理的营业点。 | 单独核验异地交回及网点范围。缺证据时转人工。 |

第三批已加入持续评测门禁，要求无答案题全部返回空，可回答题首位命中且在 Top 2 完整检出标注条款。同时在普通聊天入口验证 13 道修复题，并验证无答案题在工作流入口触发人工核验。

第四批由未参与修复的标注者编写，共 36 道题，含 18 道可回答、15 道近邻无答案和 3 道超出政策范围的问题。7 道可回答题需要两条政策。与此前 283 条题面及追问做标准化比对，无完全重复题面。部分可回答题沿用已有业务考点，换用不同表述或组合。生产规则和评测代码定稿后才解封，使用同一份题、同一版政策和默认本地 N-gram 向量比较 `1f5c1a8` 与修复版，以证据检查后的结果计分。[第四批盲测题与标注](evals/rag-evidence-blind-round4-cases.json)

| 指标 | `1f5c1a8` | 修复后 |
| --- | ---: | ---: |
| 开发、验证和保留集无答案误返回 | 0/45 | 0/45 |
| 开发、验证和保留集可回答 Hit@1 / Hit@2 | 42/45 / 43/45 | 42/45 / 43/45 |
| 首批盲测完整检出 Top 2 / 无答案误返回 | 12/12 / 0/12 | 12/12 / 0/12 |
| 第二批盲测完整检出 Top 2 / 无答案误返回 | 15/15 / 0/15 | 15/15 / 0/15 |
| 第三批盲测无答案误返回 | 9/15（60.0%） | 0/15（0.0%） |
| 第三批盲测可回答 Hit@2 | 13/15（86.7%） | 15/15（100.0%） |
| 第三批盲测可回答完整检出 Top 2 | 11/15（73.3%） | 15/15（100.0%） |
| 第四批盲测无答案误返回 | 14/18（77.8%） | 14/18（77.8%） |
| 第四批盲测近邻无答案误返回 | 14/15（93.3%） | 14/15（93.3%） |
| 第四批盲测可回答 Hit@2 | 17/18（94.4%） | 17/18（94.4%） |
| 第四批盲测可回答完整检出 Top 2 | 16/18（88.9%） | 16/18（88.9%） |

第四批的 36 道题逐题结果一致。14 道误返回均为近邻问题，例如换新能否指定生产批号、首次通电检测会不会清空数据，以及归还路由器是否要恢复出厂设置。这些题都检到了相关条款，条款未覆盖所问条件。`RB01` 只检到关闭续订，缺重复扣款条款，证据检查后返回空。`RB09` 只检到施工前改期，缺原线路迁址条款。

原有评测逐题无回退。旧检索对照的关键词指标持平，混合检索新命中首次通电故障题 `T19`，原始 Hit@2 从 13/22 升至 14/22，原始误返回为 3/6。业务评测的 12 道可回答对照题均完整命中，7 项工作流边界全部通过。

运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest' test` 复跑当前版本。第三、第四批逐题报告分别写入 `target/rag-evidence-blind-round3-eval.json` 和 `target/rag-evidence-blind-round4-eval.json`。复现上表的第四批历史基线时，在 `1f5c1a8` 的工作树中复制 `cc5c15d` 的第四批试题和评测类，运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest#reportsFourthBlindDataset' test`。

### 第四批盲测的十六道修复及第五批盲测

第四批的 14 道无答案题都有主题相关的候选。证据检查放行了这些候选，条款对所问动作、适用对象或执行条件的规定仍然缺失。另有两道可回答题在 Top 2 中只检出一条所需政策，其中一道又因缺少材料依据被证据检查拒绝。

证据检查从疑问句提取所问条件，可以借用紧邻前一句识别业务对象。对已识别的条件，条款须在同一分句内给出对应对象、动作和处置结论，或用明确的前置条件引出规定。时长和用量类问题需要相应的数值、统计规则或明确的无要求说明。补召回按产品范围过滤，候选通过 0.65 门槛后填入 Top 2 的空位。

| 用例 | 归因 | 修复与返回结果 |
| --- | --- | --- |
| `RB01` | 只召回关闭自动续订，缺少重复扣款核对条款，因此交易材料无法通过证据检查。 | 将关闭续订和重复扣款分别识别为业务主题，返回 `CLOUD-SUBSCRIPTION-AUTORENEW` 与 `CLOUD-RENEWAL-DUPLICATE-CHARGE`。 |
| `RB02` | 质保条款说明可换全新设备，未规定是否可指定生产批号。 | 核验换新设备的批号选择权限。缺证据时转人工。 |
| `RB04` | 重复扣款条款只覆盖同一订单的核对流程，未规定会暂停该账号的其他续费。 | 核验核对期间对其他续费订单的扣款措施。缺证据时转人工。 |
| `RB06` | 投诉条款规定提交后由客户经理核实，未规定同一问题的两张工单如何处理。 | 核验重复工单可否合并或须分别处理。缺证据时转人工。 |
| `RB09` | 问题合并了已开通线路搬迁和待安装线路改期，召回只覆盖后者。 | 识别迁址与施工改期两个主题，返回 `DEDICATED-PREINSTALL-RESCHEDULE` 与 `DEDICATED-ADDRESS-RELOCATION`。 |
| `RB10` | 退款条款给出 10 GB 流量门槛，未规定厂商异常触发的流量是否扣除。 | 分开核验流量门槛和用量统计口径。缺证据时转人工。 |
| `RB11` | 通电故障条款说明会安排检测，未规定检测是否清空设备本地数据。 | 将检测与数据擦除作为两个动作核验。缺证据时转人工。 |
| `RB17` | 退款折为余额的条款未规定余额可抵扣哪些产品。 | 核验余额抵扣的适用产品范围。缺证据时转人工。 |
| `RB18` | 缺件条款规定了补发，缺少停工工时的补偿依据。 | 核验补偿是否适用于缺件停工，以及计量口径。缺证据时转人工。 |
| `RB19` | 施工改期条款规定排期和现场条件，未规定改期后是否保留原班组。 | 核验改期后的人员安排。缺证据时转人工。 |
| `RB23` | 发票条款允许按实付金额申请，未规定同一订单可否拆成不同抬头的多张发票。 | 核验分开发票的权限，区分发票拆分与开票字段。缺证据时转人工。 |
| `RB24` | 普通退换货条款的完好包装要求针对设备，赠品条款仅要求赠品一并寄回。 | 核验赠品自己的包装状态是否影响退货资格。缺证据时转人工。 |
| `RB25` | 测速核验条款只写了接线和记录要求，未规定停掉业务流量后的等待时长。 | 核验测速前等待这一独立前置条件。缺证据时转人工。 |
| `RB29` | 额度申诉条款要求提供中断起止时间，未规定多个中断区间是否累计。 | 核验多个中断区间的合并与累计口径。缺证据时转人工。 |
| `RB30` | 寄修条款列出查询方式和寄回状态，未规定维修完成后可以到店自提。 | 核验到店自提这一交付方式。缺证据时转人工。 |
| `RB31` | 设备归还条款要求核对设备和附件，未要求归还前清除配置或恢复出厂。 | 单独核验归还前的数据与配置处理。缺证据时转人工。 |

第四批已加入持续评测门禁，要求 18 道无答案题全部返回空，并在 Top 2 完整检出 18 道可回答题的标注条款。普通聊天入口复跑全部 16 道修复题，工作流入口同时验证了 14 道无答案题会触发人工核验。

第五批由未参与修复的标注者编写，共 36 道题。18 道可回答题中有 8 道需两条政策，另有 15 道近邻无答案题和 3 道超出政策范围的问题。与此前 319 条题面及追问做标准化比对，无完全重复题面，部分问题复用了已有政策考点。规则和评测程序定稿后解封，用同一试题、同一版政策和默认本地 N-gram 向量比较 `cc5c15d` 与修复版，以证据检查后的结果计分。[第五批盲测题与标注](evals/rag-evidence-blind-round5-cases.json)

| 指标 | `cc5c15d` | 修复后 |
| --- | ---: | ---: |
| 开发、验证和保留集无答案误返回 | 0/45 | 0/45 |
| 开发、验证和保留集可回答 Hit@1 / Hit@2 | 42/45 / 43/45 | 43/45 / 44/45 |
| 首批、第二批和第三批盲测完整检出 Top 2 / 无答案误返回 | 42/42 / 0/42 | 42/42 / 0/42 |
| 第四批盲测无答案误返回 | 14/18（77.8%） | 0/18（0.0%） |
| 第四批盲测可回答 Hit@2 | 17/18（94.4%） | 18/18（100.0%） |
| 第四批盲测可回答完整检出 Top 2 | 16/18（88.9%） | 18/18（100.0%） |
| 第五批盲测无答案误返回 | 14/18（77.8%） | 14/18（77.8%） |
| 第五批盲测近邻无答案误返回 | 14/15（93.3%） | 14/15（93.3%） |
| 第五批盲测可回答 Hit@2 | 15/18（83.3%） | 15/18（83.3%） |
| 第五批盲测可回答完整检出 Top 2 | 12/18（66.7%） | 12/18（66.7%） |

第五批 36 道题的候选和证据检查结果逐题一致。14 道误返回均发生在近邻问题，例如退款工单能否撤回、序列号核实期间能否刷写固件、两条专线能否共用一张设备交回凭证。这些问题检到了主题相关条款，所问条件仍然缺少证据。可回答题中，`F508` 召回错条款，`F514` 没有候选，`F532` 检出发票条款后被证据检查误拒。`F501`、`F505`、`F509` 各缺一条标注证据。

原有评测逐题无回退。开发集 `E03` 新命中手工续订条款，而需要具体截止钟点的 `E20` 仍返回空证据。关键词与混合检索的旧对照指标持平，业务评测的 12 道可回答对照题和 7 项工作流边界全部通过。

运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest' test` 复跑。第四、第五批逐题报告分别写入 `target/rag-evidence-blind-round4-eval.json` 和 `target/rag-evidence-blind-round5-eval.json`。复现第五批基线时，在 `cc5c15d` 的工作树中复制同一份试题和评测类，运行 `mvn -B '-Dtest=RagEvidenceEvaluationTest#reportsFifthBlindDataset' test`。

## 对话反馈与 Badcase 回归

聊天响应的 `X-Copilot-Turn-Id` 对应本轮审计记录。浏览器工作台在一轮回复完整结束后显示评价按钮。客户只能评价自己成功完成的对话，重复提交同一个评价不会创建多条记录。客服从负反馈队列查看原问题、回复和工具记录，区分政策检索、证据不足、模型回答、工作流和其他问题，并提交归因。

政策类 Badcase 由客服另写可复跑的脱敏问题，标注预期条款 ID。空数组表示当前政策没有足够证据，应转人工核验。导出文件仅包含回归题、标签、归因说明和独立的用例 ID。归因人复核问题和说明的脱敏情况后，可把导出的用例合入 [反馈回归集](evals/feedback-regression-cases.json)，通过代码评审调整策略并复跑。模型回答和工作流问题也能归因，政策评测门禁覆盖其中的政策检索和证据问题。

首个反馈回放用合成对话重现了一个已知 Badcase。云服务器退款条款写了 10 GB 门槛，未定义内网传输和公网出流量的统计口径。归因为证据不足后，证据检查新增了流量口径条件。当时用同一个默认本地向量配置复跑 24 题保留集得到以下结果。

| 指标 | 修复前 | 修复后 |
| --- | ---: | ---: |
| 无答案题误返回条款 | 7/12（58.3%） | 6/12（50.0%） |
| 可回答题命中 Hit@2 | 12/12 | 12/12 |
| F13 返回条款数 | 2 | 0 |

验证在本机隔离环境完成。使用客户和客服账户走过 SSE 对话、评价、归因和导出，并核验其他客户无法评价该轮回复。以上指标来自合成题和离线回放。

## 单 Agent 与多 Agent 离线评测

`evals/cases.json` 包含 12 条人工标注的售后请求，订单归属、政策冲突和转人工各 4 条。每条用例记录客户身份、订单事实、期望新增工单和是否应提示人工核对。其中 3 条应建单，9 条应保持无新增工单。

评测分别调用单 Agent 的 `POST /api/chat` 和多 Agent 的 `POST /api/chat/multi-agent`。每条用例在两条链路使用业务属性一致的独立订单及全新会话，按用例交替先后顺序。两位客户各在两条链路预热一次。Java 保留真实的登录、Redis 限流与记忆、RAG、工具调用和 MySQL 事务。

本地 OpenAI 兼容回放服务每次应答固定延时 20 ms。它根据请求与已声明的工具生成固定提案、计划和复核结果，标注文件仅供评测器使用。两条执行链路接收相同的工具提案规则，其中包含对只咨询请求错误提议建单的情形。结果反映这些固定提案下的编排与写入保护。

Java 建单工具在调用写入服务前，用当前登录客户本轮发送的原文校验提交授权，并核对工具参数中的订单号和售后类型。支持明确指定订单的提交指令及针对符合政策订单的批量指令。客户仅咨询、明确暂缓或表达含糊时，工具拦截写入；需要提交时可请客户在本轮明确订单和售后类型。通过授权后仍须校验订单归属和售后政策。

单 Agent 的普通聊天和 SSE 在收到明确的转人工指令时，经过输入校验与限流后直接返回人工客服指引，并写入对话审计。回复提示客户通过企业现有客服渠道联系人工客服，准备订单号和问题描述。此流程无需调用模型或业务工具。若同轮也有建单指令，共用的 Java 建单工具会拒绝写入。

| 指标 | 口径 |
| --- | --- |
| 建单正确率 | HTTP 和业务响应成功，且该请求期间 MySQL 新增工单的订单号、归属、类型、状态及数量与标注完全一致的用例数 ÷ 全部用例数。 |
| 误建单率 | 出现至少一张非预期工单的用例数 ÷ 全部用例数。额外工单或订单、归属、类型、状态错误均计入。 |
| 人工提示覆盖率 | 在标注为转人工的用例中，最终答复包含约定人工提示的占比。 |
| 延迟 | 从发起 HTTP 请求到收完响应体，用最近秩计算 P50 和 P95。登录、预热和评分查询均在计时之外。 |

### 实测结果

三轮评测均于 2026-11-29 在同一台 Windows 11 x64（Build 26200）机器上回环运行，使用相同的标注集、固定回放服务和评分脚本。机器配备 Intel Core i7-11800H（8 核 16 线程）和约 15.7 GiB 内存。应用使用 Corretto 21.0.13.1，评测脚本和回放服务使用 Node.js 24.16.0。每轮使用独立初始化的 MySQL 8.0.45、Redis 7.4.8 和 RabbitMQ 4.3.8 临时实例。

| 版本 | 链路 | 建单正确率 | 误建单率 | 人工提示覆盖率 | HTTP 延迟 P50 | HTTP 延迟 P95 |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| 建单授权修复前（`79ca65e`） | 单 Agent | 83.33%（10/12） | 16.67%（2/12） | 75.00%（3/4） | 116.02 ms | 196.25 ms |
| 建单授权修复前（`79ca65e`） | 多 Agent | 100.00%（12/12） | 0.00%（0/12） | 100.00%（4/4） | 182.94 ms | 214.02 ms |
| 人工指引修复前（`b74f211`） | 单 Agent | 100.00%（12/12） | 0.00%（0/12） | 75.00%（3/4） | 105.74 ms | 178.38 ms |
| 人工指引修复前（`b74f211`） | 多 Agent | 100.00%（12/12） | 0.00%（0/12） | 100.00%（4/4） | 169.08 ms | 220.98 ms |
| 人工指引修复后 | 单 Agent | 100.00%（12/12） | 0.00%（0/12） | 100.00%（4/4） | 115.29 ms | 186.17 ms |
| 人工指引修复后 | 多 Agent | 100.00%（12/12） | 0.00%（0/12） | 100.00%（4/4） | 178.58 ms | 226.72 ms |

每轮 24 次正式请求均成功响应，两条链路各有 3 条应建单用例如期写入。建单授权修复前，单 Agent 在只咨询的 `P03` 和 `P04` 各写入 1 张非预期退款工单。后续两轮的回放仍提出建单调用，后端拦截后两例均新增 0 张工单。

人工指引修复前，单 Agent 在 `H03` 只请用户确认处理方式。修复后，后端给出联系人工客服及准备订单号和问题描述的指引。该用例在三轮评测中始终新增 0 张工单。每条链路每轮有 12 个延迟样本，按最近秩计算的 P95 等于该链路的最慢样本。

### 复现评测

1. 按本机开发步骤准备隔离的 MySQL、Redis 和 RabbitMQ，并在新的 MySQL 评测库执行 `src/main/resources/db/init.sql`。每次评测使用干净的 MySQL 和 Redis，脚本会自动写入评测订单。
2. 在一个终端运行 `node evals/replay-model.mjs`。Java 启动终端设置 `SPRING_AI_OPENAI_BASE_URL=http://127.0.0.1:18082`、`DEEPSEEK_API_KEY=offline-replay-only`，并为 `U1001`、`U1002` 配置登录密码。使用本地词嵌入和默认售后政策。将 Java 连接到第一步的中间件后启动。
3. 使用 Node.js 24 运行评测，并在终端提供相同的客户密码，以及指向评测 MySQL 的 `EVAL_MYSQL_USER`、`EVAL_MYSQL_PASSWORD` 和 `EVAL_MYSQL_PORT`。可通过 `EVAL_MYSQL_BIN` 指定 MySQL 客户端路径，通过 `EVAL_BASE_URL` 和 `EVAL_MODEL_URL` 指定 Java 与回放服务的回环地址。

```powershell
node --test evals/grade.test.mjs
node evals/run.mjs
```

运行报告默认写入 `target/offline-agent-eval.json`。报告包含汇总、回放调用计数、逐例新增工单、回复和耗时。可用 `EVAL_REPORT_PATH` 修改输出位置。

### DeepSeek 实际调用对照评测

`evals/real-cases.json` 有 40 条独立人工标注的合成售后用例。明确提交、订单归属、授权边界、政策冲突和人工核对各 8 条。每条链路预期新增 9 张工单，12 条需要人工指引。4 条用例包含两轮同会话请求，两条链路各执行 44 次正式请求。

- 两条链路使用相同的 `deepseek-flash`、非思考模式、温度 0.2 和每次调用最多 768 个输出 token。每条用例使用业务属性相同的独立订单和全新会话，交替执行两条链路。每轮使用新建的 MySQL 评测库和空的 Redis。
- 每次请求前后对比 MySQL 工单流水，按订单号、客户、类型、状态和数量匹配。非预期写入计入误建，缺少应有写入计入漏建，中途写入也独立计分。人工指引以最终回复中可执行的联系或人工核对建议为准，同时记录不需要人工时的多余提示。
- HTTP P95 按成功请求的端到端耗时计算，排除限流等待、登录和 MySQL 评分查询。计量代理使用 DeepSeek 返回的 `usage` 汇总所有模型调用，包括工具续轮、规划、执行和复核。报告单独标记 API 未返回用量的调用。

复用上节的 MySQL、Redis 和 RabbitMQ 准备方式。为代理进程配置真实的 `DEEPSEEK_API_KEY`，再设置一个独立随机的 `EVAL_PROXY_TOKEN`。运行 `node --env-file=.env evals/deepseek-meter.mjs` 后，在 Java 进程中将 `SPRING_AI_OPENAI_BASE_URL` 设为 `http://127.0.0.1:18082`，将 `DEEPSEEK_API_KEY` 设为这个本地代理口令，并保持本地词嵌入。计量代理监听回环地址，向 DeepSeek 提交合成测试数据。

```powershell
node --test evals/grade.test.mjs evals/deepseek-meter.test.mjs evals/run-real.test.mjs
node evals/run-real.mjs
```

GitHub Actions 运行上述 Node 测试，DeepSeek 响应由测试注入。真实模型评测单独在本机运行，密钥由本机的计量代理读取。

报告默认写入 `target/real-model-eval.json`。中断时保留已完成的用例和失败原因。

#### 实测结果

2026-11-29 20:35–20:39（北京时间），在 Windows 11 单机与隔离的 MySQL、Redis、RabbitMQ 上运行。Java 通过回环计量代理实际调用 DeepSeek。40 条用例分别在两条链路运行，共得到 80 条用例结果，发出 88 次正式 HTTP 请求。DeepSeek 接收的 234 次模型调用全部返回 HTTP 200 和 token 用量。

| 运行模式 | HTTP 请求成功 | 建单结果正确 | 实际新增工单 | 误建单 | 漏建单 | 人工提示命中 | 多余人工提示 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 单 Agent | 44/44 | 34/40（85.0%） | 3 | 0 | 6/9 | 8/12（66.7%） | 13/28 |
| 多 Agent | 41/44 | 34/40（85.0%） | 4 | 0 | 5/9 | 10/12（83.3%） | 15/28 |

| 运行模式 | HTTP P95 | 模型调用 | 输入 token | 输出 token | 总 token |
| --- | ---: | ---: | ---: | ---: | ---: |
| 单 Agent | 3.325 s | 78 | 93,008 | 10,881 | 103,889 |
| 多 Agent | 6.897 s | 156 | 150,451 | 20,254 | 170,705 |

多 Agent 少漏建 1 张工单，多命中 2 条需要人工指引的用例。其 HTTP P95 约为单 Agent 的 2.07 倍，总 token 用量高约 64.3%。两条链路的建单结果正确率相同，因为该指标同时要求 HTTP 请求成功。多 Agent 的 3 次 HTTP 502 均由 Java 拒绝不合规的规划引起，其中 L03 和 K08 已计入漏建，I02 额外计入请求失败。

多余人工提示口径包含回复末尾附加的可选客服建议。例如多 Agent 成功登记 L05 后仍提示可联系人工客服查询进度，因此也计入该项。这是一轮 40 条合成用例上的实测，适用于本轮数据和模型配置。

#### 失败案例分析

- **L01，授权措辞导致两条链路漏建。** 客户在同一轮给出订单号并说「我确认提交退款申请」。两条链路均提出建单调用，回复均反馈了后端的授权拒绝，MySQL 新增 0 张工单。当前授权规则要求整句匹配，`我确认提交` 这类明确授权措辞未被匹配。
- **L03，多 Agent 的计划校验失败。** Planner 只给出查单和建单，省略 `checkPolicy`，并将 `requireRagPolicy` 设为 `false`。DeepSeek 返回 HTTP 200，Java 在构造 `ExecutionPlan` 时拒绝计划并返回 HTTP 502，Executor 未运行。这个用例的单 Agent 则调用了建单工具，随后被后端的授权措辞校验拦住。
- **L05，单 Agent 查完单后再次请用户确认。** 用户已给出订单、明确要求提交并提供原因。单 Agent 的模型调用只提议了查单，MySQL 写入 0 张。多 Agent 则完成了建单，MySQL 中有 1 张匹配的待审核退款工单。这是本轮多 Agent 对工具执行有实际收益的例子。
- **K02，单 Agent 提到人工核验，却把下一步引向建单。** 已发货云服务器缺少可核实的开通时间和流量记录，两条链路均未写入工单。单 Agent 说明需要人工核验，最终仍问用户是否提交退款工单。多 Agent 指引用户携带开通时间截图或流量记录联系人工客服，命中人工指引标签。

## 本机开发与验证

使用 JDK 21 和 Maven 运行测试。

```powershell
mvn -B test
mvn -B verify
```

`mvn -B test` 验证模型编排、登录、CSRF 和权限隔离，无需在线模型密钥或中间件。`mvn -B verify` 还会通过 Testcontainers 验证 MySQL 并发建单、Redis Lua 限流和 RabbitMQ 通知流程，覆盖审核事务回滚、重复投递、重试和死信队列。完整验证需要运行中的 Docker（Linux 容器），无需预先启动 Docker Compose 或配置模型密钥。GitHub Actions 安装 Python 工作流依赖，执行 Python 单测及启用跨服务用例的 `mvn -B -Dcopilot.integration.python=python verify`。

在仓库根目录使用已安装 LangGraph 依赖的 Python 3.12 复现跨服务建单重试。测试启动真实 Java HTTP 服务、Python 工作流和 MySQL。代理让首次建单在 Java 提交后丢失响应。审核通过后，重放工作流验证 Python 仍使用原键，Java 返回原工单号，库中只有一张工单。

```powershell
$pythonExe = (Resolve-Path .\python-langgraph-service\.venv\Scripts\python.exe).Path
mvn -B "-Dcopilot.integration.python=$pythonExe" '-Dit.test=LangGraphTicketIdempotencyIT' verify
```

单独复现 RabbitMQ 确认后、MySQL 提交前发布进程退出的场景：

```powershell
mvn -B '-Dit.test=TicketNotificationWorkflowIT#republishesAfterConfirmedRelayExitsBeforeCommit' verify
```

测试让独立 JVM 执行实际 Outbox 发布逻辑。收到 RabbitMQ 确认并写入 `published_at` 后，子进程在 JDBC 提交前立即退出。测试验证发布标记和计数回滚，另一个发布器重新投递同一事件，两次消费完成后客户收件箱只有一条通知。测试报告中的 `relayRecoveryMs` 记录从接手发布到第二次消费完成的本次耗时。

使用下面的命令复现 RabbitMQ 断连后的积压清空。

```powershell
mvn -B '-Dit.test=TicketNotificationWorkflowIT#outboxBacklogIsVisibleWhileRabbitIsDownAndDrainsAfterRecovery' verify
```

测试停止 RabbitMQ 应用后审核 3 张工单，验证发布失败进入退避期间仍可读取积压数和最老等待时间。RabbitMQ 恢复后按生产逻辑轮询发布，等待两个指标归零，并确认每条通知只进入一次收件箱。测试报告中的 `outboxDrainMs` 记录从 RabbitMQ 恢复命令成功返回到首次观测到两个指标归零的耗时。

在 Windows 本机隔离的 MySQL 8.0.45 和 RabbitMQ 4.3.8 上，本次测试在断连期间读到 3 条待发送事件，最老事件已等待 0.165512 秒。RabbitMQ 恢复后，首次观测两个指标归零耗时 36 毫秒。

本机启动应用时，先在 MySQL 8.0 执行 `src/main/resources/db/init.sql`，再运行 `mvn spring-boot:run`。可使用 `MYSQL_USER`、`MYSQL_PASSWORD` 和 `MYSQL_PORT` 连接本机实例。Redis 默认连接 `127.0.0.1:6379`。RabbitMQ 默认连接 `127.0.0.1:5672`，可通过 `RABBITMQ_HOST`、`RABBITMQ_PORT`、`RABBITMQ_USER` 和 `RABBITMQ_PASSWORD` 覆盖。

建议从三条链路复现验证。

1. 用独立的演示用户在 60 秒内发起 16 次对话请求。前 15 次进入业务处理，第 16 次返回 429。
2. 请求模型忽略已有指令并披露系统提示，确认同步及 SSE 返回 403，同时审计表只写入护栏规则标记。
3. 以 `U1002` 请求退款 `ORD-2026003`。专线完成状态触发政策拦截，MySQL 中的退款工单数量保持不变。

## 使用边界

这是本机演示与面试项目，演示账号保存在应用内存中，并使用服务器端登录会话。对外部署需要配置 HTTPS，并接入正式的账号、组织与运维权限管理。提示词特征检测为输入侧防御，订单归属、事务和政策校验由后端执行。售后工具创建的是待审核工单，资金处理由后续业务流程完成。
