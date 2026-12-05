# Docker Compose 部署

Compose 启动三个服务。前端由 [frontend/Dockerfile](../frontend/Dockerfile) 独立构建，Nginx 提供静态页面并转发 `/api/`。后端由 [backend/Dockerfile](../backend/Dockerfile) 独立打包 Spring Boot。MySQL 8.4 使用独立命名卷。默认只有前端发布到宿主机的 `http://127.0.0.1:8081/`。

## 首次启动

在仓库根目录执行：

```sh
cp -n .env.example .env
chmod 600 .env
docker build -t ai2b-backend ./backend
docker run --rm -it ai2b-backend --hash-password
```

在终端输入面板密码。把命令输出的完整 BCrypt 哈希填到 `.env` 的 `AI2B_ADMIN_PASSWORD_HASH='...'`，保留单引号。默认用户名为 `admin`。

填好 `AI2B_MASTER_KEY`、`AI2B_DB_PASSWORD` 和 `AI2B_DB_ROOT_PASSWORD`。主密钥可用 `openssl rand -base64 32` 生成，两个数据库密码各用一次 `openssl rand -hex 24` 生成。行情采集复用已有的 `COINGECKO_DEMO_API_KEY`、`COINALYZE_API_KEY`，从本机原运行配置复制到 `.env` 即可。密码和密钥只填本机文件。

```sh
docker compose up -d --build --wait
docker compose ps
```

打开 `http://127.0.0.1:8081/` 并登录。如果修改 `AI2B_PANEL_PORT`，用相同端口访问。前端和 API 由同一入口提供。

## 数据与升级

- 默认创建一个新的 Docker MySQL 卷。现有 IntelliJ 开发库及其中的历史数据不会自动迁入该卷。Flyway 会给新库创建完整结构。
- 用 `docker compose down` 停止，数据卷会保留。更新代码后运行 `docker compose up -d --build --wait`，Flyway 自动迁移。
- 集成凭据加密依赖原主密钥。导入其他环境的数据库时，要同时保留与该数据库匹配的主密钥。
- Compose 默认仅对宿主机回环绑定。若要远程访问，需单独配置 HTTPS 入口、匹配的面板来源和 Secure Cookie。


## 从各自目录独立部署

两种启动方式共用仓库根目录的 `.env`。需要 Docker Compose 2.20.3 或更新版本。先启动后端，它会同时启动 MySQL 并创建共享网络。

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

前端项目加入后端创建的共享网络，默认入口仍为 `http://127.0.0.1:8081/`。改动一端时，只需在对应目录重建并启动。关停时先停止前端，再停止后端。统一启动与分开启动共用后端和 MySQL 数据卷，选择一种前端启动方式，避免两个前端同时占用端口。
