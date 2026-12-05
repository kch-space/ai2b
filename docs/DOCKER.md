# Docker Compose 部署

前端和后端分别从各自目录使用 Docker Compose 部署。前端由 [frontend/Dockerfile](../frontend/Dockerfile) 独立构建，Nginx 提供静态页面并转发 `/api/`。后端由 [backend/Dockerfile](../backend/Dockerfile) 独立打包 Spring Boot。后端直接连接已有 MySQL。默认只有前端发布到宿主机的 `http://127.0.0.1:8081/`。

## 首次启动

在仓库根目录执行：

```sh
cp -n .env.example .env
chmod 600 .env
docker build -t ai2b-backend ./backend
docker run --rm -it ai2b-backend --hash-password
```

在终端输入面板密码。把命令输出的完整 BCrypt 哈希填到 `.env` 的 `AI2B_ADMIN_PASSWORD_HASH='...'`，保留单引号。默认用户名为 `admin`。

配置根目录 `.env`：

- `AI2B_MASTER_KEY` 用 `openssl rand -base64 32` 生成。已有集成凭据需要继续使用其原主密钥。
- `AI2B_DB_HOST` 默认 `host.docker.internal`（Docker Desktop 指向宿主机），`AI2B_DB_PORT` 默认 `3306`，`AI2B_DB_NAME` 默认 `ai2b`。远程库或 Linux Docker Engine 可填写容器能访问的主机名或 IP。
- `AI2B_DB_USERNAME` 和 `AI2B_DB_PASSWORD` 填写已有项目库的账号。确保 MySQL 监听容器可达的地址、数据库账号允许该来源，并具备项目库的读写权限。连接默认要求 TLS。
- `COINGECKO_DEMO_API_KEY`、`COINALYZE_API_KEY` 可复用原运行配置。密码和密钥只填本机文件。

## 数据与升级

首版部署前，在仓库根目录用 MySQL 管理账号执行一次汇总 SQL。脚本创建并选中 `ai2b`，然后建表、创建索引并写入默认集成配置。部署账号只需访问已初始化的库。

```sh
mysql -h 127.0.0.1 -u mysql_admin -p < backend/sql/init.sql
```

请确认 `AI2B_DB_NAME=ai2b`。后端启动和重启只连接已初始化的数据库。

- 如果需要沿用预发布库的数据，先保留原库和备份，另行安排数据迁移。
- 依次在 `frontend/` 和 `backend/` 执行 `docker compose down`，宿主机 MySQL 继续运行。
- 配置已有数据库时保留匹配的集成加密主密钥。Compose 默认仅绑定宿主机回环地址。

## 从各自目录独立部署

前端和后端共用仓库根目录的 `.env`。需要 Docker Compose 2.20.3 或更新版本。先启动后端，它会连接已有 MySQL 并创建共享网络。

```sh
cd backend
docker compose build
docker compose up -d --wait
```

然后在另一个终端从仓库根目录进入前端：

```sh
cd frontend
docker compose build
docker compose up -d --wait
```

前端项目加入后端创建的共享网络，默认入口仍为 `http://127.0.0.1:8081/`。改动一端时，只需在对应目录重建并启动。关停时先停止前端，再停止后端。修改前端监听配置后，在对应目录执行 `docker compose up -d` 以应用变更。

## 从其他设备访问面板

在根目录 `.env` 中配置前端端口绑定。可以绑定宿主机特定的局域网 IP，或用 `0.0.0.0` 监听所有 IPv4 网卡。将示例中的地址改成浏览器实际访问的宿主机地址。

```dotenv
AI2B_PANEL_BIND_IP=0.0.0.0
AI2B_PANEL_PORT=8081
AI2B_PANEL_ORIGIN=http://192.168.1.10:8081
```

浏览器访问 `AI2B_PANEL_ORIGIN` 对应的地址。该变量用于后端校验集成设置的访问来源，只有绑定 IP 或端口变化时更新前端容器，来源变化时也更新后端容器。后端继续通过共享 Docker 网络提供 API。

## 后端监听端口与前端上游

`AI2B_BACKEND_PORT` 设置后端容器内的监听端口，默认 `8080`。前端 Nginx 默认使用共享网络上的 `http://backend:<端口>`。后端健康检查随监听端口更新。

需要访问另一个域名、端口或挂载路径时，在根目录 `.env` 设置完整的 `AI2B_API_UPSTREAM`，例如 `https://api.example.com/panel`。浏览器继续请求同源的 `/api/...`，Nginx 将其转发到 `https://api.example.com/panel/api/...`。查询参数会一并传递。所配的上游也需提供健康检查路由，例如 `/panel/actuator/health`。

升级到支持这些配置的前端镜像时需要构建一次。之后修改端口时，依次在 `backend/` 和 `frontend/` 执行 `docker compose up -d --wait`。只修改上游 URL 时，更新前端容器即可。

公网 HTTPS 在代理层终止 TLS 时，`AI2B_PANEL_ORIGIN` 应填写浏览器实际访问的 HTTPS 源。代理需保留该地址的 `Host`，如使用非默认端口也需保留端口。修改后重新创建后端容器。
