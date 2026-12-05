<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { panelFetch } from '../api/session'
import ScanRange from './ScanRange.vue'

const props = defineProps<{ overview?: boolean }>()

type Point = { t: number; o?: string; h?: string; l?: string; c?: string; v?: string; bv?: string; r?: string; s?: string }
type Series = { symbol: string; missingPoints: number; history: Point[] }
type Coin = { id: string; symbol: string; last_updated?: string; current_price?: string; market_cap?: string; total_volume?: string; circulating_supply?: string; price_change_percentage_24h?: string }
type Market = { symbol: string; exchange: string; base_asset: string; quote_asset: string }
type Signal = { symbol: string; outcome: string; windowStart: string; relativeVolume: string | null; oiChangeRatio: string | null }
type Feed = {
  id: string; provider: string
  attempt: { status: string; attemptedAt: string | null; retryAt: string | null; error: string | null }
  snapshot: { collectedAt: string; data: (Series | Coin | Market)[] } | null
}

const headings: Record<string, string> = {
  coins: '聚合现货行情', 'future-markets': '永续合约覆盖', 'ohlcv-history': '5 分钟 K 线',
  'open-interest-history': '持仓名义价值（USD）', 'funding-rate-history': '资金费率（供应商原值）',
  'long-short-ratio-history': '多空比', 'liquidation-history': '多空爆仓金额（USD）',
}
const statuses: Record<string, string> = {
  OK: '采集成功', WAITING: '等待采集', NOT_CONFIGURED: '待配置 API Key', ERROR: '采集失败', UNSUPPORTED: '标的不支持',
}
function statusLabel(feed: Feed) {
  if (feed.attempt.status === 'WAITING' && feed.snapshot) return '已有快照 · 等待更新'
  return statuses[feed.attempt.status] ?? feed.attempt.status
}

const feeds = ref<Feed[]>([])
const missingProviders = computed(() => [...new Set(feeds.value
  .filter(feed => feed.attempt.status === 'NOT_CONFIGURED').map(feed => feed.provider))])
const diagnosticFeeds = computed(() => feeds.value.filter(feed => feed.attempt.status !== 'NOT_CONFIGURED'))
const configured = computed(() => diagnosticFeeds.value.length > 0)
const futuresConfigured = computed(() => diagnosticFeeds.value.some(feed => feed.provider === 'Coinalyze'))
const coinFeed = computed(() => feeds.value.find(feed => feed.id === 'coins'))
const symbols = ref<string[]>([])
const signals = ref<Signal[]>([])
const signalLabels: Record<string, string> = { MATCH: "命中", NO_MATCH: "未命中", UNKNOWN: "等待连续样本" }
const selected = ref('ohlcv-history')
const error = ref('')
const loading = ref(false)
const active = computed(() => feeds.value.find(feed => feed.id === selected.value))
const coins = computed(() => (feeds.value.find(feed => feed.id === 'coins')?.snapshot?.data ?? []) as Coin[])
const markets = computed(() => (feeds.value.find(feed => feed.id === 'future-markets')?.snapshot?.data ?? []) as Market[])
const coveredAssets = computed(() => [...new Set(markets.value.map(market => market.base_asset))].sort())
const scanHits = computed(() => signals.value.filter(signal => signal.outcome === 'MATCH').length)
const scanUnknown = computed(() => signals.value.filter(signal => signal.outcome === 'UNKNOWN').length)

const rows = computed(() => {
  const snapshots = new Map(((active.value?.snapshot?.data ?? []) as Series[]).map(series => [series.symbol, series]))
  return symbols.value.map(symbol => ({ symbol, series: snapshots.get(symbol) }))
})
const formatTime = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium' })
function time(value?: string | number | null) {
  if (value == null) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '—' : formatTime.format(date)
}
let controller: AbortController | undefined
let timer: ReturnType<typeof setInterval> | undefined
let savedScanRevision = 0

function updateScanSymbols(enabledSymbols: string[]) {
  savedScanRevision++
  symbols.value = enabledSymbols
}

async function refresh() {
  if (loading.value) return
  const scanRevision = savedScanRevision
  const request = new AbortController()
  controller = request
  const timeout = setTimeout(() => request.abort(), 5000)
  loading.value = true
  error.value = ''
  try {
    const response = await panelFetch(props.overview ? '/api/v1/market-providers?summary=true' : '/api/v1/market-providers', { signal: request.signal, cache: 'no-store' })
    if (!response.ok) throw new Error()
    const result = await response.json() as { feeds: Feed[]; symbols: string[]; signals: Signal[] }
    if (controller === request) {
      feeds.value = result.feeds
      if (scanRevision === savedScanRevision) symbols.value = result.symbols
      signals.value = result.signals
    }
  } catch {
    if (controller === request) error.value = '暂时无法读取数据源状态。'
  } finally {
    clearTimeout(timeout)
    if (controller === request) { controller = undefined; loading.value = false }
  }
}

onMounted(() => { void refresh(); timer = setInterval(refresh, 30_000) })
onUnmounted(() => { clearInterval(timer); const request = controller; controller = undefined; request?.abort() })
</script>

<template>
  <div class="page-heading">
    <div><h1>{{ overview ? '市场概览' : '第三方数据源' }}</h1><p v-if="!overview" class="page-description">行情与合约指标约每 5 分钟采集，永续合约覆盖每 24 小时更新。</p></div>
    <button :disabled="loading" @click="refresh">{{ overview ? '刷新概览' : '刷新状态' }}</button>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }}</p>
  <p v-else-if="loading && !feeds.length" role="status">正在读取采集状态…</p>
  <section v-if="missingProviders.length" class="panel">
    <h2>{{ overview ? '数据源待配置' : '配置 API Key' }}</h2>
    <p v-for="provider in missingProviders" :key="provider" class="note">
      <strong>{{ provider }}</strong>
      <template v-if="!overview"> · 设置后端环境变量 <code>{{ provider === 'CoinGecko' ? 'COINGECKO_DEMO_API_KEY' : 'COINALYZE_API_KEY' }}</code> 后重启。</template>
    </p>
    <a v-if="overview" class="text-link" href="#/providers">查看配置方式 →</a>
  </section>
  <ScanRange v-if="!overview && feeds.length" :signals="signals" @saved="updateScanSymbols" />
  <section v-if="!overview && configured" class="panel">
    <h2>采集状态</h2>
    <div class="provider-table"><table>
      <thead><tr><th>数据</th><th>供应商</th><th>状态</th><th>快照时间（UTC+8）</th><th>下次允许请求</th></tr></thead>
      <tbody><tr v-for="feed in diagnosticFeeds" :key="feed.id">
        <td>{{ headings[feed.id] }}</td><td>{{ feed.provider }}</td>
        <td>{{ statusLabel(feed) }}<small v-if="feed.attempt.error"> · {{ feed.attempt.error }}</small></td>
        <td>{{ time(feed.snapshot?.collectedAt) }}</td><td>{{ time(feed.attempt.retryAt) }}</td>
      </tr></tbody>
    </table></div>
  </section>
  <section v-if="overview && (coins.length || coinFeed && coinFeed.attempt.status !== 'NOT_CONFIGURED')" class="panel">
    <h2>聚合现货行情 · CoinGecko</h2>
    <p class="note">最近成功采集（UTC+8）{{ time(coinFeed?.snapshot?.collectedAt) }}</p>
    <p v-if="coinFeed?.attempt.error" class="warning">{{ coinFeed.attempt.error }}{{ coins.length ? '，下方为上次成功快照。' : '' }}</p>
    <p v-else-if="!coins.length" class="note">等待首批现货行情。</p>
    <div v-if="coins.length" class="provider-table"><table>
      <thead><tr><th>资产</th><th>价格（USD）</th><th>24h 涨跌（%）</th><th>市值（USD）</th><th>24h 成交额（USD）</th><th>流通量</th><th>源更新时间</th></tr></thead>
      <tbody><tr v-for="coin in coins" :key="coin.id">
        <td>{{ coin.symbol.toUpperCase() }}</td><td>{{ coin.current_price ?? '—' }}</td>
        <td>{{ coin.price_change_percentage_24h ?? '—' }}</td><td>{{ coin.market_cap ?? '—' }}</td>
        <td>{{ coin.total_volume ?? '—' }}</td><td>{{ coin.circulating_supply ?? '—' }}</td><td>{{ time(coin.last_updated) }}</td>
      </tr></tbody>
    </table></div>
  </section>
  <section v-if="overview && futuresConfigured && signals.length" class="panel">
    <div class="panel-heading"><h2>放量与 OI 联动 · Coinalyze</h2><a class="text-link" href="#/signals">查看信号历史 →</a></div>
    <p class="note">扫描 {{ signals.length }} 个合约 · 命中 {{ scanHits }} 个 · 数据不足 {{ scanUnknown }} 个</p>
    <p class="note">使用闭合 5 分钟数据。成交量达到前 12 根均量的 2 倍，且 USD 名义持仓量变化达到 5% 时命中。</p>
    <div class="provider-table"><table>
      <thead><tr><th>永续合约</th><th>状态</th><th>窗口起点（UTC+8）</th><th>成交量倍数</th><th>OI 变化（%）</th></tr></thead>
      <tbody><tr v-for="signal in signals" :key="signal.symbol">
        <td>{{ signal.symbol }}</td><td>{{ signalLabels[signal.outcome] }}</td><td>{{ time(signal.windowStart) }}</td>
        <td>{{ signal.relativeVolume == null ? '—' : Number(signal.relativeVolume).toFixed(2) }}</td>
        <td>{{ signal.oiChangeRatio == null ? '—' : (Number(signal.oiChangeRatio) * 100).toFixed(2) }}</td>
      </tr></tbody>
    </table></div>
  </section>
  <section v-if="!overview && futuresConfigured" class="panel">
    <h2>永续合约采样</h2>
    <p>扫描标的（{{ symbols.length }} 个合约）{{ symbols.join('、') }}</p>
    <details v-if="markets.length">
      <summary>关注币种的覆盖样本（{{ markets.length }} 个市场）</summary>
      <p v-for="asset in coveredAssets" :key="asset">{{ asset }} · {{ markets.filter(market => market.base_asset === asset).length }} 个市场</p>
      <p v-for="market in markets" :key="market.symbol">{{ market.symbol }} · {{ market.exchange }} · {{ market.base_asset }}/{{ market.quote_asset }}</p>
    </details>
    <label>历史指标
      <select v-model="selected">
        <option v-for="feed in feeds.filter(item => item.id.endsWith('-history'))" :key="feed.id" :value="feed.id">{{ headings[feed.id] }}</option>
      </select>
    </label>
    <p v-if="active?.snapshot" class="note">最近成功快照（UTC+8）{{ time(active.snapshot.collectedAt) }}</p>
    <p v-if="!rows.length" class="note">当前没有启用的扫描合约。</p>
    <template v-for="{ symbol, series } in rows" :key="symbol">
      <p v-if="!series" class="note">{{ symbol }} · 暂无该指标样本</p>
      <details v-else>
        <summary>{{ symbol }} · {{ series.history.length }}/288 点 · 缺 {{ series.missingPoints }} 点</summary>
        <div class="provider-table"><table>
          <thead><tr><th>时间（UTC+8）</th>
            <template v-if="selected === 'ohlcv-history'"><th>开</th><th>高</th><th>低</th><th>收</th><th>成交量</th><th>主动买入量</th></template>
            <template v-else-if="selected === 'liquidation-history'"><th>多头爆仓</th><th>空头爆仓</th></template>
            <th v-else-if="selected === 'long-short-ratio-history'">多空比</th><th v-else>收盘值</th>
          </tr></thead>
          <tbody><tr v-for="point in series.history.slice(-24).reverse()" :key="point.t">
            <td>{{ time(point.t * 1000) }}</td>
            <template v-if="selected === 'ohlcv-history'"><td>{{ point.o }}</td><td>{{ point.h }}</td><td>{{ point.l }}</td><td>{{ point.c }}</td><td>{{ point.v }}</td><td>{{ point.bv ?? '—' }}</td></template>
            <template v-else-if="selected === 'liquidation-history'"><td>{{ point.l }}</td><td>{{ point.s }}</td></template>
            <td v-else>{{ point.r ?? point.c }}</td>
          </tr></tbody>
        </table></div>
      </details>
    </template>
  </section>
</template>

<style scoped>
.provider-table { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; text-align: left; white-space: nowrap; }
td, th { padding: .65rem .75rem; border-bottom: 1px solid var(--line, #63636344); }
.panel { margin-bottom: 1rem; }
details, label { display: block; margin-block: .75rem; }
</style>
