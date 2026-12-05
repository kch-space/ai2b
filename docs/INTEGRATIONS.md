# Telegram 与 AI 服务端集成

> V7 后，Telegram 和 AI 配置及手动连接测试继续可用。Coinalyze 信号分析的当前流程见下节。旧 Binance 事件接口已移除。V9 的 Coinalyze 自动通知配置见 [第三方数据源](PROVIDERS.md#实时命中的-telegram-通知)，本文旧事件相关流程为历史参考。

[返回项目介绍](../README.md)

## Coinalyze 信号手动分析

1. 在 `/#/settings/ai` 保存模型服务地址、模型 ID 和 API Key，勾选“启用手动 AI 信号分析”。连接与回复测试仍可在开关关闭时使用。
2. 在 `/#/signals` 的「采集记录」展开一条具备有效证据的记录，点击“生成 AI 分析”。点击后直接调用已配置的模型，可能产生服务商费用。规则回放和未知判定没有分析入口。
3. 后端用合约、规则版本和窗口起点查找数据库中的记录，发送信号判定、相对成交量、成交量基线和 USD 名义 OI 证据。回复解释判定、提供可能的解释并说明数据局限，页面展示纯文本、模型名称与生成时间。

前端使用 `POST /api/v1/integrations/ai/signal-analysis`，请求包含 `confirmed`、AI 配置 `version`、`symbol`、`ruleVersion`、`windowStart`。接口沿用管理员会话、CSRF、防重复提交和 AI 集成 10 秒冷却。服务端复核配置版本、启用状态和证据，用已有模型客户端执行有超时的调用。若请求期间配置版本变更，需重新点击生成。

审计记录请求状态，报告在当前页面展示，刷新、翻页或离开页面后可重新生成。首版使用现有信号和集成表，无需数据库迁移。模型调用由“生成 AI 分析”按钮触发，采集、规则判定和 Telegram 通知继续独立运行。

## 历史集成说明

更新日期：2026-11-28。下述配置、调用与持久化代码已实现；真实 Telegram/AI 联调及 MySQL V4/V5 验收尚未执行。

## 已实现与边界

- Telegram：保存/替换/删除 Token、Chat ID、最低等级、证据选项；getMe 连接验证、从 `/start` 一次性发现 Chat ID、真实测试消息；启用后新预警写独立 Telegram outbox。
- AI：OpenAI-compatible Base URL、API Key、模型、temperature/max_tokens；模型列表连接检查、固定提示词回复测试；事件页手动研究与报告持久化。
- 所有集成默认关闭；**测试仍可在自动发送/事件分析开关关闭时执行**，但每次需独立确认。没有配置密钥时不可测试。
- AI 不自动扫描、不参与价格规则，不保证报告正确，也不包含自动下单、Bot 命令轮询或收益承诺。
- 前端只保留显示偏好；集成不再使用浏览器草稿，密钥由后端保存，不回显。

## 使用顺序

1. 首次部署前，执行 [数据库初始化 SQL](../backend/sql/init.sql)，再启动后端与前端。
2. 在 `/#/settings/telegram` 填写 Bot Token，保持通知关闭，点击“保存服务端配置”并确认。
3. 在机器人会话发送 `/start`（群组发送 `/start@机器人用户名`），点击主界面的“从 /start 获取 Chat ID”。还没打开机器人时，可先获取一次，通过结果中的链接打开它。核对会话、选择“使用此 Chat ID”并保存。已有 Chat ID 时，可展开“手动绑定与更多选项”直接填写。
4. 点击“发送测试消息”，确认接收 Chat ID；Telegram 返回 message_id 才显示发送确认，**不等于接收人已阅读**。
5. 确认目标无误后勾选“启用真实 Telegram 预警”并确认保存。只对后续应通知的 OPEN / ESCALATE / REMIND / RESOLVE 新增队列，不回播旧事件。
6. `/#/settings/ai` 配置服务商地址、模型与 Key，保存后确认执行连接/回复测试。模型列表没有列出该模型不等于回复必定失败，部分兼容服务不支持 `/models`。
7. 需要分析时允许手动 AI 事件分析；在事件详情点击“分析本事件”，确认将该事件价格/变化率/时间证据发送给指定模型。报告按事件与配置版本保存，仅文本展示。

未保存修改时禁用真实测试；请求带保存版本，避免前端测试过期配置。按集成串行执行并设 10 秒本机冷却，不自动轮询外部测试。网络取消/超时可能发生在服务商已接受之后，先核对记录再重试。

## 从 /start 获取 Chat ID 的边界

- 仅在本机用户点击并确认后调用 `getMe`、`getUpdates(timeout=0, limit=100)`；没有后台轮询、命令回复或自动 `/start` 绑定。
- 只从最早 100 条待处理更新中的普通消息筛选 `/start`、`/start@当前机器人`（可带参数），按 Chat ID 去重，列出私人会话/群组的名称、ID 和时间。完整消息及参数不返回、不写入审计或数据库；选择不是身份认证，必须人工核对接收人。
- 不传 `offset`（不确认消费或跳过更新）、不改变 `allowed_updates`、不删除 webhook。Telegram 仅保留有限时间的待处理更新，已被其他程序消费、积压超过 100 条或历史订阅未包含 message 时可能找不到；可以重新发送 `/start` 或手填 Chat ID。本功能不会清理积压来找最新消息。
- 不应与其他 `getUpdates` 程序同时使用；HTTP/JSON 409 显示 webhook/轮询冲突，用户自行处理或改为手填，不自动抢占。短请求未必能检测到其他消费者存在。
- 配置版本冲突、没有 Token、未确认或未登录操作都不能获取；10 秒冷却与操作审计仍生效。获取后改 Token/配置、刷新失败或版本变化会清空候选，避免误用旧接收人。
- 选择会话仅填入表单，通知开关不变；必须再次保存后才改变目标。尚无 Chat ID 时不能启用预警或发送测试消息。

## Telegram 通知状态

Telegram 默认关闭。当前 P1 规则命中可在设置中启用自动通知。旧 MOCK 记录保留作历史查询，待处理的旧模拟任务停止执行。

连接验证与测试消息每次均需确认。测试成功不会自动启用预警，也不会回播旧事件。

## 密钥与部署

新保存的 Token 和 API Key 以明文保存在数据库，配置接口只返回 `secretConfigured`。模型回复回显当前 API Key 时会替换为 `[REDACTED]`。数据库及其备份包含凭据。

集成管理 API 需要管理员会话。写入需要 CSRF 令牌、JSON 请求体与 `X-AI2B-Action: integration-admin`。

## AI 外部地址与 SSRF 防护

- 可以在面板中填写任意公网 AI 服务的 HTTPS Base URL，支持自定义端口。URL 不允许包含用户名、密码、查询参数或片段。
- 后端所在环境的 `localhost`、`127.0.0.1` 和 `::1` 支持 HTTP 和 HTTPS。本地名称必须解析为回环地址。
- 公网域名在建立连接时解析并检查，后端拒绝指向私网、链路本地和组播地址的连接。
- Telegram 固定 `https://api.telegram.org`，不允许自定义转发地址。
- 禁用重定向、系统代理和连接自动重试；连接超时 5s、总调用 20s、响应最大 128KiB；AI 文本最长 16000 字符。

## 通知可靠性

- Telegram worker 领取 V9 创建的实时信号队列。发送状态见信号历史。
- 事件/history/Telegram outbox 同事务；Telegram 使用发送时的配置版本及固定 Chat ID，不将旧任务改发新接收人。
- 任何 Telegram 配置保存都会取消 PENDING / PROCESSING 旧版本任务；已开始的外部请求不能保证撤回，其完成结果另有尝试审计。
- Telegram 状态 `PENDING → PROCESSING → SENT`；429 明确拒绝可按服务商等待时间/指数退避重试（最多 5 次）。
- **Telegram sendMessage 无幂等键。** 网络/超时/5xx 结果未知、真实发送租约过期时进入 DEAD，需人工核对，不自动重发以免重复消息。无 DEAD 人工重试接口；队列 ID 写入消息用于核对。
- 配置停用/版本改变为 CANCELLED；SENT 只表示 Telegram 明确接受。保存版本 fencing 与尝试审计保留，不宣称端到端 exactly-once。
- `integrations.telegram-worker-enabled=false` 停止 Telegram worker；手动确认的测试接口独立。

## API

| 接口 | 说明 |
| --- | --- |
| `GET /api/v1/integrations` | 脱敏 Telegram/AI 配置及最近审计 |
| `PUT /api/v1/integrations/{telegram|ai}` | `{version, enabled, settings, secret?, clearSecret}`；secret 空/省略保留，clearSecret 删除 |
| `POST /api/v1/integrations/telegram/test/connect` | `{confirmed:true, version}`；getMe |
| `POST /api/v1/integrations/telegram/test/chats` | `{confirmed:true, version}`；getMe + 单次 getUpdates；返回 botUsername、chats（chatId/type/title/username/lastMessageAt），不自动保存 |
| `POST /api/v1/integrations/telegram/test/send` | 明确确认真实测试发送 |
| `POST /api/v1/integrations/ai/test/connect` | 明确确认请求模型列表 |
| `POST /api/v1/integrations/ai/test/reply` | 明确确认固定测试提示词调用，可能收费 |
| `POST /api/v1/integrations/ai/test/analyze` | 加 `eventId`，需要允许手动分析；持久化当时证据与研究报告 |
| `GET /api/v1/integrations/ai/reports/{eventId}` | 最近 10 份持久化报告 |
| `GET /api/v1/integrations/audit` | 最近 30 条安全操作审计，不含密钥 |

保存版本冲突或缺少凭据返回 409，参数无效返回 400，未登录返回 401，写入校验失败返回 403，请求过频返回 429，外部失败返回 502。审计中 REQUESTED 没有最终 SUCCESS/FAILED 表示进程或提交曾中断，不能据此断言外部操作未执行。

## 验证与仍未验证

2026-11-28 历史验收（当时版本）：后端 95 项、前端 107 项测试通过；生产打包及前端 typecheck/build 通过。覆盖加密持久化/权限/主密钥丢失、密钥不回传、Origin/Host/远程请求拒绝、地址白名单与私网拒绝、实际本机 HTTP 重定向不跟随、provider 请求/响应契约、明确确认/冷却/版本、新事件 Telegram outbox、改配置取消、429 重试、真实租约过期不重发、AI 报告持久化、前端确认与文本安全展示。

使用 H2/MySQL 兼容模式、模拟 provider 及隔离本机 HTTP 服务。浏览器使用空 H2 测试库联调了配置读取和确认弹窗；未输入真实密钥、未发 Telegram 消息、未调用外部模型、未修改真实 MySQL。真实 MySQL V4/V5、服务商可达性/地区限制、通知送达和长时间运行仍需用户配置与明确确认后验证。本轮增加 Token-only 保存、/start 筛选/去重、冲突/确认/版本/冷却、候选选择与清空、响应校验的自动测试；没有执行真实 Telegram 调用或新增浏览器验收。

## 后续接入

优先完成真实环境验收、数据库备份恢复和通知核对与重试；再按需接入 Telegram Bot 查询、更多模型提供方、本机模型兼容验证及自动异步 AI。当前仅手动单次读取 `/start` 辅助配置，不包含 Bot 查询/命令回复/webhook/后台轮询、自动 AI 或任意内网模型地址；不能通过放宽 SSRF 策略来绕过连接错误。具体依赖与验收条件见 [路线图](ROADMAP.md)。
