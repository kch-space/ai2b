# 面板登录

后端使用单管理员账号和服务器端会话，行情、供应商状态和集成 API 均要求登录。未设置密码哈希时，受保护的接口保持关闭。健康检查只返回服务状态。

## 本机启用

在交互式终端运行以下命令。密码输入不回显，生成器不启动后端或连接数据库。

```sh
mvn -f backend/pom.xml package
java -jar backend/target/crypto-intelligence-backend-0.1.0-SNAPSHOT.jar --hash-password
```

在 IntelliJ 的 `CryptoIntelligenceApplication` 运行配置中添加环境变量 `AI2B_ADMIN_PASSWORD_HASH`，值为生成的完整 BCrypt 哈希。可选 `AI2B_ADMIN_USERNAME`，默认 `admin`。保留原有数据源环境变量，然后重启后端。浏览器用原密码登录。

也可以把哈希写入 Git 忽略的后端开发配置 `application-dev.yml` 的顶层 `auth.password-hash`。YAML 用单引号包裹哈希。环境变量通过终端设置时也用单引号，防止其中的美元符号被 shell 展开。避免把明文密码或哈希提交到仓库。

## 会话与访问范围

- 会话 Cookie 使用 HttpOnly、SameSite=Strict，闲置 30 分钟过期。登录后更换会话 ID，退出时使会话失效。
- 1 分钟内连续 5 次登录失败后，后续登录请求返回 429，直至这一分钟窗口结束。限流按单实例的管理员登录入口计算。
- 登录、退出、保存配置和外部测试均校验 CSRF。Telegram 和 AI 的手动测试仍要求操作确认。
- 开发端口继续监听回环地址。生产 profile 的会话 Cookie 强制 Secure。如通过 HTTPS 代理使用开发 profile，可设置 `AI2B_SECURE_COOKIE=true`。前端和 `/api` 应使用同一 HTTPS 来源。
- 现有 Telegram、AI 管理接口仍限本机。公网反代和远程管理入口未在本次配置。
