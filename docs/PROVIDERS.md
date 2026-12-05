# 第三方数据源

「概览」显示第三方行情与信号，主导航的「数据源」提供配置和采集诊断（`/#/providers`）。页面每 30 秒读取库中的快照，源端请求由后端每 5 分钟执行。数据源独立配置，可只启用一家。

| 后端进程环境变量 | 用途 |
| --- | --- |
| `COINGECKO_DEMO_API_KEY` | 启用 CoinGecko Demo，批量读取 BTC、ETH 的美元现货价格、市值、24h 成交额、24h 涨跌及流通量 |
| `COINALYZE_API_KEY` | 启用 Coinalyze，先发现永续合约，再按供应商标的 ID 批量读取历史指标 |
| `COINALYZE_SYMBOLS` | 逗号分隔的 Coinalyze ID，默认 `BTCUSDT_PERP.A,ETHUSDT_PERP.A`，最多 4 个。可先看覆盖列表，再加入 BTW 或 ARIA 的对应合约 ID |

环境变量由启动进程传入。项目不会自动加载 `backend/.env`。Key 只走供应商固定 HTTPS 地址的请求头。状态接口只返回采集状态、脱敏错误和数据。

### 运行方式

按原方式启动后端即可，现有第三方采集由 API Key 独立开启。旧 Binance 采集、同步接口和价格规则调度已下线。

## 数据与规则

- CoinGecko 的聚合现货价格使用 USD。Coinalyze 快照带供应商标的 ID，覆盖页显示交易所代码及报价资产。
- Coinalyze 采集最近 24 小时内已闭合的 5 分钟 K 线、OI、资金费率、多空比及多空爆仓。OI 与爆仓请求 USD 转换，资金费率显示供应商原值。缺少样本时显示缺点数。
- Coinalyze 批量查询按标的消耗额度。默认每轮 5 类 × 2 个标的，另有每日覆盖发现。429/503 按 Retry-After 暂停同供应商请求。失败时保留上次成功快照，页面可核对采集时间、错误和退避时间。
- V6 由应用 Flyway 从 `db/application` 加载。MySQL 与 H2 使用同一份 SQL。每个数据流保留最近一次成功结果及采集时间。V6 不会重写现有 Binance 行情、检查点或事件。
- 放量 + OI 影子规则按同一合约对齐窗口。最近闭合窗口成交量至少为前 12 根均值 2 倍，且 USD 名义 OI 相比上一根增减至少 5% 时命中。缺失、时间未对齐或基线无效时显示未知。名义 OI 受价格影响。命中只在数据源页面显示，旧 Binance 事件仍可在事件中心查看。
- 验收时对 BTC/ETH 核对同市场口径，用覆盖列表验证 BTW/ARIA 并记录 24–72 小时断点、延迟与返回状态。真实供应商 Key、长期 SLA 和额度需在实际运行中确认。

[CoinGecko API](https://docs.coingecko.com/reference/coins-markets) · [Coinalyze API](https://api.coinalyze.net/v1/doc/)
