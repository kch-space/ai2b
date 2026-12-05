<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { panelFetch } from '../api/session'
import SignalAnalysis from './SignalAnalysis.vue'
import NotificationTestPanel from './NotificationTestPanel.vue'

type Signal = {
  symbol: string; outcome: 'MATCH' | 'NO_MATCH' | 'UNKNOWN'; windowStart: string
  relativeVolume: string | null; oiChangeRatio: string | null; ruleVersion: number; reason: string
  evidence: { volume: string; baselineVolumes: string[]; previousOiUsd: string; latestOiUsd: string } | null
}
type Delivery = { status: string; attempts: number; updatedAt: string; messageId: string | null; detail: string | null }
type Entry = { signal: Signal; evaluatedAt: string | null; delivery: Delivery | null }
type HistoryPage = { items: Entry[]; total: number; symbols: string[] }
const mode = ref<'history' | 'replay'>('history')
const notificationTestOpen = ref(false)
const symbol = ref('')
const outcome = ref('')
const hours = ref(24)
const page = ref(1)
const history = ref<HistoryPage>({ items: [], total: 0, symbols: [] })
const replay = ref<Signal[]>([])
const loading = ref(false)
const error = ref('')
const statuses = { MATCH: '命中', NO_MATCH: '未命中', UNKNOWN: '未知' }
const deliveryLabels: Record<string, string> = {
  PENDING: '待发送', SENDING: '发送中', SENT: 'Telegram 已接受',
  FAILED: '发送失败', UNKNOWN: '结果未知 · 待核对', CANCELLED: '已取消',
}
const deliveryDetails: Record<string, string> = {
  RATE_LIMITED: 'Telegram 限流，等待重试', RETRY_LIMIT: '限流重试次数已用完',
  CONFIG_CHANGED: '通知配置已变更', REJECTED: 'Telegram 拒绝请求',
  DELIVERY_UNKNOWN: '未收到确定的发送结果', LEASE_EXPIRED: '发送过程中断，结果未知',
}
const reasons: Record<string, string> = {
  NOTIFICATION_TEST: '限时阈值测试已入队',
  COMPLETE: '样本完整', MISSING_VOLUME_BASELINE: '缺少连续成交量基线',
  MISSING_ALIGNED_SAMPLE: '缺少当前 K 线或对齐的持仓量', INVALID_BASELINE: '基线无有效成交量或持仓量',
}
const format = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium' })
const time = (value: string) => format.format(new Date(value))
const numeric = (value: string | null, factor = 1) => value === null ? '—' : (Number(value) * factor).toFixed(2)
const symbols = computed(() => mode.value === 'history' ? history.value.symbols : [...new Set(replay.value.map(item => item.symbol))])
const replayBySymbol = computed(() => replay.value.filter(item => !symbol.value || item.symbol === symbol.value))
const replaySummary = computed(() => ({
  hits: replayBySymbol.value.filter(item => item.outcome === 'MATCH').length,
  evaluated: replayBySymbol.value.filter(item => item.outcome !== 'UNKNOWN').length,
  unknown: replayBySymbol.value.filter(item => item.outcome === 'UNKNOWN').length,
}))
const replayRows = computed(() => replayBySymbol.value.filter(item => !outcome.value || item.outcome === outcome.value))
const total = computed(() => mode.value === 'history' ? history.value.total : replayRows.value.length)
const entries = computed<Entry[]>(() => mode.value === 'history' ? history.value.items
  : replayRows.value.slice((page.value - 1) * 30, page.value * 30).map(signal => ({ signal, evaluatedAt: null, delivery: null })))
const pages = computed(() => Math.max(1, Math.ceil(total.value / 30)))
let request: AbortController | undefined

async function load() {
  request?.abort()
  const current = new AbortController()
  request = current
  const timeout = setTimeout(() => current.abort(), 8000)
  const loadingMode = mode.value
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ symbol: symbol.value, outcome: outcome.value, hours: String(hours.value), page: String(page.value) })
    const path = loadingMode === 'history' ? '/api/v1/signals?' + params : '/api/v1/signals/replay'
    const response = await panelFetch(path, { signal: current.signal, cache: 'no-store' })
    if (!response.ok) throw new Error()
    if (loadingMode === 'history') {
      const data = await response.json() as HistoryPage
      if (request === current) history.value = data
    } else {
      const data = await response.json() as Signal[]
      if (request === current) replay.value = data
    }
  } catch {
    if (request === current) error.value = '无法读取信号，请重试。'
  } finally {
    clearTimeout(timeout)
    if (request === current) { request = undefined; loading.value = false }
  }
}

function selectMode(next: 'history' | 'replay') {
  if (next === mode.value) return
  mode.value = next
  symbol.value = ''
  outcome.value = ''
  page.value = 1
  void load()
}

function filter() {
  page.value = 1
  if (mode.value === 'history') void load()
}
function move(offset: number) {
  page.value += offset
  if (mode.value === 'history') void load()
}
onMounted(load)
onUnmounted(() => {
  const current = request
  request = undefined
  current?.abort()
})
</script>

<template>
  <div class="page-heading">
    <div><h1>放量与 OI 信号</h1><p class="page-description">Coinalyze · 闭合 5 分钟窗口</p></div>
    <button :disabled="loading" @click="load">{{ mode === 'history' ? '刷新记录' : '重新回放' }}</button>
  </div>
  <details class="panel" @toggle="notificationTestOpen = ($event.currentTarget as HTMLDetailsElement).open">
    <summary>Telegram 限时通知测试</summary>
    <NotificationTestPanel v-if="notificationTestOpen" @queued="load" />
  </details>
  <section class="panel signal-panel">
    <div class="signal-actions">
      <button :aria-pressed="mode === 'history'" @click="selectMode('history')">采集记录</button>
      <button :aria-pressed="mode === 'replay'" @click="selectMode('replay')">规则回放</button>
    </div>
    <p v-if="mode === 'replay'" class="note">使用最近 24 小时快照重新计算。回放结果仅供当前查看。</p>
    <div class="signal-actions signal-filters">
      <label>合约 <select v-model="symbol" @change="filter"><option value="">全部合约</option><option v-for="item in symbols" :key="item">{{ item }}</option></select></label>
      <label>判定 <select v-model="outcome" @change="filter"><option value="">全部判定</option><option v-for="(label, value) in statuses" :key="value" :value="value">{{ label }}</option></select></label>
      <label v-if="mode === 'history'">时间 <select v-model.number="hours" @change="filter"><option :value="24">最近 24 小时</option><option :value="168">最近 7 天</option><option :value="720">最近 30 天</option></select></label>
    </div>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <p v-else-if="loading" role="status">正在读取信号…</p>
    <template v-else>
      <p v-if="mode === 'replay' && replay.length" class="note">可判定 {{ replaySummary.evaluated }} 个窗口 · 命中 {{ replaySummary.hits }} · 未知 {{ replaySummary.unknown }}</p>
      <p v-if="!entries.length" class="note">当前筛选范围内暂无信号记录。</p>
      <div v-else class="signal-table">
        <table>
          <thead><tr><th>窗口起点（UTC+8）</th><th>合约</th><th>规则</th><th>判定</th><th>成交量倍数</th><th>OI 变化（%）</th><th v-if="mode === 'history'">Telegram</th><th>证据</th></tr></thead>
          <tbody><tr v-for="{ signal, evaluatedAt, delivery } in entries" :key="`${signal.symbol}:${signal.ruleVersion}:${signal.windowStart}`">
            <td>{{ time(signal.windowStart) }}</td><td>{{ signal.symbol }}</td><td>{{ signal.ruleVersion === 0 ? '通知测试' : `v${signal.ruleVersion}` }}</td>
            <td :class="{ success: signal.outcome === 'MATCH', warning: signal.outcome === 'UNKNOWN' }">{{ statuses[signal.outcome] }}</td>
            <td>{{ numeric(signal.relativeVolume) }}</td><td>{{ numeric(signal.oiChangeRatio, 100) }}</td>
            <td v-if="mode === 'history'" :class="{ success: delivery?.status === 'SENT', warning: delivery?.status === 'UNKNOWN' }">
              {{ delivery ? deliveryLabels[delivery.status] ?? delivery.status : '—' }}
            </td>
            <td><details>
              <summary>查看</summary>
              <p>{{ reasons[signal.reason] ?? signal.reason }}</p>
              <p v-if="evaluatedAt">记录于 {{ time(evaluatedAt) }}</p>
              <template v-if="delivery">
                <p>Telegram {{ deliveryLabels[delivery.status] ?? delivery.status }} · 尝试 {{ delivery.attempts }} 次</p>
                <p>更新时间（UTC+8）{{ time(delivery.updatedAt) }}</p>
                <p v-if="delivery.messageId">消息编号 {{ delivery.messageId }}</p>
                <p v-if="delivery.detail">{{ deliveryDetails[delivery.detail] ?? delivery.detail }}</p>
              </template>
              <template v-if="signal.evidence">
                <p>当期成交量 {{ signal.evidence.volume }}</p>
                <p>前 12 根成交量（由早到晚）</p>
                <ul class="baseline-values"><li v-for="(value, index) in signal.evidence.baselineVolumes" :key="index">{{ value }}</li></ul>
                <p>前一期 OI（USD）{{ signal.evidence.previousOiUsd }}</p>
                <p>当期 OI（USD）{{ signal.evidence.latestOiUsd }}</p>
              </template>
              <SignalAnalysis v-if="mode === 'history' && signal.ruleVersion !== 0 && signal.evidence && signal.outcome !== 'UNKNOWN'"
                :symbol="signal.symbol" :rule-version="signal.ruleVersion" :window-start="signal.windowStart" />
            </details></td>
          </tr></tbody>
        </table>
      </div>
      <div v-if="total" class="signal-actions pager">
        <button :disabled="page <= 1" @click="move(-1)">上一页</button>
        <span>第 {{ page }} / {{ pages }} 页 · {{ total }} 条</span>
        <button :disabled="page >= pages" @click="move(1)">下一页</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.signal-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
.signal-actions button[aria-pressed="false"] { background: #142132; color: #b8c9df; border-color: #34465f; }
.signal-filters { margin-block: 20px; gap: 18px; }
.signal-filters label { display: flex; align-items: center; gap: 8px; color: #b0c0d3; font-size: 13px; }
.signal-table { overflow-x: auto; }
.signal-table details { white-space: normal; min-width: 48px; }
.signal-table summary { cursor: pointer; color: #9aead3; }
.baseline-values { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 4px 8px; padding: 0; list-style: none; }
.pager { justify-content: flex-end; margin-top: 20px; color: #b0c0d3; font-size: 13px; }
</style>
