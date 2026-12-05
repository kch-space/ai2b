# ai2b · Crypto Intelligence

面向个人研究的加密货币市场监控、预警与分析平台，让重要信息主动找到人。

当前数据源为 CoinGecko 和 Coinalyze，分别提供聚合现货行情及永续合约指标。

## 当前开发状态

| 模块 | 当前能力 |
| --- | --- |
| 工程与数据 | Java 21 / Spring Boot、Vue 3 / TypeScript、MySQL、SQL 手动初始化、本机健康检查 |
| 第三方行情 | CoinGecko 现货行情，Coinalyze 永续合约覆盖、K 线、OI、费率、多空比和爆仓 |
| 信号与事件 | 概览显示 Coinalyze 放量与 OI 影子信号，支持采集记录与快照回放 |
| Telegram | 加密配置、连接验证、Chat ID 发现、手动测试和实时信号自动通知 |
| AI | OpenAI-compatible 连接与回复测试，配置与手动测试 |

Binance 采集、同步接口和价格规则已下线。当前数据库保存第三方快照、信号判定、Telegram 通知队列、集成配置及配置操作审计。

## 页面导航

| 页面 | 地址 | 内容 |
| --- | --- | --- |
| 概览 | `/#/` | CoinGecko 现货行情、Coinalyze 放量与 OI 信号 |
| 数据源 | `/#/providers` | Key 配置提示、采集诊断、合约覆盖和样本 |
| 信号历史 | `/#/signals` | 按合约、判定和时间查询，展开证据或回放当前快照 |
| 设置 | `/#/settings` | 显示偏好、Telegram、AI、系统与规则；真实操作二次确认 |

面板需要单管理员登录。首次启动前生成密码哈希并配置后端，见 [面板登录](docs/AUTH.md)。

## Docker Compose 部署与启动

需要 Docker Engine 和 Docker Compose 2.20.3 或更新版本。前端、后端独立构建，共用仓库根目录的 `.env`。后端连接已有 MySQL，前端由 Nginx 托管并转发 `/api/`。

### 1. 首次配置

在仓库根目录执行：

```bash
cp -n .env.example .env
chmod 600 .env
docker build -t ai2b-backend ./backend
docker run --rm -it ai2b-backend --hash-password
```

在交互式终端输入面板密码，将生成的哈希填入根目录 `.env` 的 `AI2B_ADMIN_PASSWORD_HASH='...'`，保留单引号。默认用户名为 `admin`。

| 环境变量 | 配置值 |
| --- | --- |
| `AI2B_MASTER_KEY` | 用 `openssl rand -base64 32` 生成。保存集成凭据后须保留同一主密钥。 |
| `AI2B_DB_HOST`、`AI2B_DB_PORT` | Docker Desktop 上的宿主机默认使用 `host.docker.internal:3306`，远程库填写容器可达的地址。 |
| `AI2B_DB_NAME`、`AI2B_DB_USERNAME`、`AI2B_DB_PASSWORD` | 首版库名填写 `ai2b`，并提供该库的用户名和密码。 |
| `COINGECKO_DEMO_API_KEY`、`COINALYZE_API_KEY` | 按需填入已有数据源 Key，启用对应采集。 |
| `AI2B_PANEL_BIND_IP`、`AI2B_PANEL_PORT` | 默认监听 `127.0.0.1:8081`。设为 `0.0.0.0` 可监听宿主机所有 IPv4 网卡。 |
| `AI2B_BACKEND_PORT`、`AI2B_API_UPSTREAM` | 后端容器监听端口默认 `8080`。上游默认 `http://backend:<后端端口>`，可填写含路径前缀的完整 URL。 |
| `AI2B_PANEL_ORIGIN` | 从其他设备访问时填写浏览器使用的面板地址，如 `http://192.168.1.10:8081`，供集成设置校验来源。 |

部署前，在仓库根目录用 MySQL 管理账号执行一次初始化 SQL。

```bash
mysql -h 127.0.0.1 -u mysql_admin -p < backend/sql/init.sql
```

### 2. 分开启动前后端

终端一，从仓库根目录启动后端。先确认已有 MySQL 可以从容器连接：

```bash
cd backend
docker compose build
docker compose up -d --wait
```

终端二，从仓库根目录启动前端：

```bash
cd frontend
docker compose build
docker compose up -d --wait
```

默认访问 [本机面板](http://127.0.0.1:8081/)。后端会创建共享网络，前端加入该网络后即可访问 API。只更新一端时，在对应目录重新执行构建和启动命令。

### 3. 停止服务

先在 `frontend/` 执行 `docker compose down`，再在 `backend/` 执行同一命令。宿主机 MySQL 继续运行。Flyway 会在后端启动时迁移配置指向的数据库。 [部署细节](docs/DOCKER.md)

## Mac 本地开发启动

需要 JDK 21、Maven 3.8.9+、npm 10+、MySQL 8.0.16+（支持 TLS）。Node.js 支持 22.22.2+（22.x）或 24.15+；本机已验证 Node 26.5.0，见 `frontend/.node-version`。

本机开发配置位于 Git 忽略的 `backend/src/main/resources/application-dev.yml`。新环境复制同目录 `.example`，填写真实值并设置权限：

```bash
cp backend/src/main/resources/application-dev.yml.example backend/src/main/resources/application-dev.yml
chmod 600 backend/src/main/resources/application-dev.yml
```

首版启动前，执行 `backend/sql/init.sql` 创建 `ai2b` 和业务表。建库与账号配置见[开发说明](docs/DEVELOPMENT.md#数据库配置与首次初始化)。

```bash
# 终端一：仓库根目录，默认 dev；IDEA 也可直接运行主类
mvn -f backend/pom.xml spring-boot:run
```

```bash
# 终端二
cd frontend
npm ci
npm run dev
```

首页：http://127.0.0.1:5173 · 应用健康：http://127.0.0.1:8080/api/v1/health · 数据库健康：http://127.0.0.1:8080/actuator/health

前后端默认监听本机，面板数据接口需要管理员会话。

## Telegram / AI 接入

1. 设置页填写配置，先保持关闭，确认保存至后端。Telegram 可先仅保存 Token，再打开机器人发送 `/start`，回页面获取并选择 Chat ID、确认保存；也可手填。Token/API Key 使用 AES-GCM 加密，不回传明文。
2. 明确确认后执行 Telegram 连接/测试消息、AI 连接/回复测试；即使自动功能关闭，手动测试也会真实联网，可能发送消息或产生费用。
3. 确认接收人后，可在 Telegram 设置启用实时通知并选择 P1 及以上。当前规则命中属于 P1，发送结果可在「信号历史」查看。
4. 启用手动 AI 分析后，在事件详情确认发送该事件证据并生成报告；模型输出需人工核实。

开发主密钥默认首次保存时创建于 `~/.ai2b/integration.key`（0600），须与数据库分别备份。生产 profile 必须注入稳定的 `AI2B_MASTER_KEY`，通过 `mvn -f backend/pom.xml clean package` 打包，再显式激活 prod。JAR 始终排除本地 dev 配置。

在面板中填写 AI 服务的 Base URL。公网服务使用 HTTPS，后端所在环境的回环地址也支持 HTTP。完整配置见[集成说明](docs/INTEGRATIONS.md)。

## 后续开发与接入

1. **先验真实环境：** MySQL 首版初始化、主密钥备份恢复、长期采集、用户确认的 Telegram/AI 联调。
2. **再补安全与运维：** 完整认证、通知人工核对/重试、队列监控、部署与恢复。
3. **完善 P0：** 自选、ticker/更多币种、规则编辑与版本切换、RVOL/OI/资金费率规则及完整业务验收。
4. **按需扩展：** Telegram Bot 查询、自动/异步 AI 报告、历史效果统计与回测；现货、订单簿、链上数据须先核实授权与成本。

详细优先级、依赖与验收见[后续路线图](docs/ROADMAP.md)。

## 文档

[设计方案](docs/DESIGN.md) · [开发进度与验证](docs/DEVELOPMENT.md) · [前端页面](docs/FRONTEND.md) · [K 线](docs/KLINES.md) · [市场指标](docs/METRICS.md) · [价格预警](docs/ALERTS.md) · [Telegram / AI](docs/INTEGRATIONS.md) · [后续路线图](docs/ROADMAP.md)

第三方行情、永续合约数据源与影子规则见 [接入说明](docs/PROVIDERS.md)。
