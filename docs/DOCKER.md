# Docker Compose 部署

可以从仓库根目录同时部署前后端，也可以从各自目录分开部署。前端由 [frontend/Dockerfile](../frontend/Dockerfile) 独立构建，Nginx 提供静态页面并转发 `/api/`。后端由 [backend/Dockerfile](../backend/Dockerfile) 独立打包 Spring Boot。后端直接连接已有 MySQL。默认只有前端发布到宿主机的 `http://127.0.0.1:8081/`。

## 首次启动

在仓库根目录执行：

```sh
cp -n .env.example .env
chmod 600 .env
docker build -t ai2b-backend ./backend
docker run --rm -it ai2b-backend --hash-password
```

在终端输入面板密码。把命令输出的完整 BCrypt 哈希填到 `.env` 的 `AI2B_ADMIN_PASSWORD_HASH='...'`，保留单引号。默认用户名为 `admin`。

根目录 `.env` 必填项只有 `AI2B_ADMIN_PASSWORD_HASH`、`AI2B_DB_USERNAME` 和 `AI2B_DB_PASSWORD`。其他项按需取消注释。

- AI API Key 和 Telegram Bot Token 在面板配置，值以明文保存在数据库。
- `AI2B_DB_HOST` 默认 `host.docker.internal`（Docker Desktop 指向宿主机），`AI2B_DB_PORT` 默认 `3306`，`AI2B_DB_NAME` 默认 `ai2b`。远程库或 Linux Docker Engine 可填写容器能访问的主机名或 IP。
- `AI2B_DB_USERNAME` 和 `AI2B_DB_PASSWORD` 填写已有项目库的账号。确保 MySQL 监听容器可达的地址、数据库账号允许该来源，并具备项目库的读写权限。连接默认要求 TLS。
- `COINGECKO_DEMO_API_KEY`、`COINALYZE_API_KEY` 可复用原运行配置。密码和密钥只填本机文件。

## 数据与升级

首版部署前，在仓库根目录用 MySQL 管理账号执行一次汇总 SQL。脚本创建并选中 `ai2b`，然后建表、创建索引并写入默认集成配置。部署账号只需访问已初始化的库。

```sh
mysql -h 127.0.0.1 -u mysql_admin -p < backend/sql/init.sql
```

后端默认连接 SQL 创建的 `ai2b` 库。后端启动和重启只连接已初始化的数据库。

已有数据库升级到可配置扫描名单时，先在仓库根目录执行以下迁移。将 `ai2b` 换成实际库名。首次部署的初始化 SQL 已包含该表。

```sh
mysql -h 127.0.0.1 -u mysql_admin -p ai2b < backend/sql/migrations/001-scan-watchlist.sql
```

升级时保留当前 `COINALYZE_SYMBOLS`，新版首次读取会将它导入数据库。之后在「数据源 → 扫描范围」管理名单。

- 数据库与备份包含明文集成凭据。Compose 默认绑定宿主机回环地址。

## 从根目录部署前后端

配置根目录 `.env` 并初始化 MySQL 后，在仓库根目录执行：

```sh
docker compose up -d --build --wait
```

前端会在后端健康检查通过后启动，默认入口为 `http://127.0.0.1:8081/`。在根目录执行 `docker compose down` 可停止前后端，宿主机 MySQL 继续运行。

如果此前从各自目录部署，请先在 `frontend/` 执行 `docker compose down`，再从根目录启动。根目录与独立后端使用同一个 Compose 项目名，原独立前端则是另一个项目，需先释放面板端口。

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

在根目录 `.env` 中配置前端端口绑定。可以绑定宿主机特定的局域网 IP，或用 `0.0.0.0` 监听所有 IPv4 网卡。改完后，在部署目录执行 `docker compose up -d`，然后在浏览器打开宿主机的局域网 IP 和面板端口。

```dotenv
AI2B_PANEL_BIND_IP=0.0.0.0
AI2B_PANEL_PORT=8081
```


## 后端监听端口与前端上游

`AI2B_BACKEND_PORT` 设置后端容器内的监听端口，默认 `8080`。前端 Nginx 默认使用共享网络上的 `http://backend:<端口>`。后端健康检查随监听端口更新。

需要访问另一个域名、端口或挂载路径时，在根目录 `.env` 设置完整的 `AI2B_API_UPSTREAM`，例如 `https://api.example.com` 或带挂载前缀的 `https://api.example.com/panel`，无需追加 `/api`。Nginx 使用上游域名作为 HTTP Host。浏览器继续请求同源的 `/api/...`，Nginx 将其转发到 `https://api.example.com/panel/api/...`。查询参数会一并传递。所配的上游也需提供健康检查路由，例如 `/panel/actuator/health`。

升级到支持这些配置的前端镜像时需要构建一次。使用根目录部署时，端口变更后执行 `docker compose up -d --wait`。分开部署时，在 `backend/`、`frontend/` 依次执行该命令。只修改上游 URL 时，更新前端容器即可。
