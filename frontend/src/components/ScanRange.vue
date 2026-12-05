<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { panelFetch } from '../api/session'

type Market = { symbol: string; exchange: string; asset: string; quote: string }
type Entry = { symbol: string; enabled: boolean; market: Market | null; lastCompleteWindow: string | null }
type ScanConfig = { version: number; limit: number; entries: Entry[] }
type Signal = { symbol: string; outcome: string; windowStart: string }

const props = defineProps<{ signals: Signal[] }>()
const emit = defineEmits<{ saved: [symbols: string[]] }>()
const path = '/api/v1/market-providers/scan'
const saved = ref<ScanConfig | null>(null)
const entries = ref<Entry[]>([])
const query = ref('')
const searched = ref(false)
const markets = ref<Market[]>([])
const busy = ref(false)
const error = ref('')
const notice = ref('')
const enabledCount = computed(() => entries.value.filter(entry => entry.enabled).length)
const dirty = computed(() => JSON.stringify(entries.value.map(({ symbol, enabled }) => ({ symbol, enabled })))
  !== JSON.stringify(saved.value?.entries.map(({ symbol, enabled }) => ({ symbol, enabled }))))
const scanResults = computed(() => new Map(props.signals.map(signal => [signal.symbol, signal])))
const recentComplete = new Map<string, string>()
watch(() => props.signals, signals => {
  for (const signal of signals) {
    if (signal.outcome !== 'UNKNOWN') recentComplete.set(signal.symbol, signal.windowStart)
  }
}, { immediate: true })
const formatter = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short' })
let controller: AbortController | undefined

function lastComplete(entry: Entry) {
  const observed = recentComplete.get(entry.symbol)
  const window = observed && (!entry.lastCompleteWindow || Date.parse(observed) > Date.parse(entry.lastCompleteWindow))
    ? observed : entry.lastCompleteWindow
  return window ? formatter.format(new Date(window)) : '—'
}

function state(entry: Entry) {
  if (saved.value?.entries.find(item => item.symbol === entry.symbol)?.enabled !== entry.enabled) return '待保存'
  if (!entry.enabled) return '已停用'
  const live = scanResults.value.get(entry.symbol)
  if (!live) return '待采集'
  if (live.outcome === 'UNKNOWN') return '数据不足'
  return live.outcome === 'MATCH' ? '命中' : '未命中'
}

async function request<T>(url: string, init: RequestInit, signal: AbortSignal): Promise<T> {
  const response = await panelFetch(url, { ...init, cache: 'no-store', signal })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    throw new Error(typeof body?.message === 'string' ? body.message : `扫描范围接口返回 HTTP ${response.status}`)
  }
  return response.json()
}

async function run(action: (signal: AbortSignal) => Promise<void>) {
  if (busy.value) return
  const current = new AbortController()
  controller = current
  busy.value = true
  error.value = ''
  notice.value = ''
  const timeout = setTimeout(() => current.abort(), 8000)
  try {
    await action(current.signal)
  } catch (e) {
    if (controller === current) error.value = current.signal.aborted ? '请求超时，请重新读取名单。'
      : e instanceof Error ? e.message : '无法更新扫描名单'
  } finally {
    clearTimeout(timeout)
    if (controller === current) {
      controller = undefined
      busy.value = false
    }
  }
}

function apply(config: ScanConfig) {
  if (!Array.isArray(config.entries) || !Number.isSafeInteger(config.version) || !Number.isSafeInteger(config.limit)) {
    throw new Error('无法读取扫描名单，请确认后端已更新。')
  }
  saved.value = config
  entries.value = config.entries.map(entry => ({ ...entry }))
}

function load() {
  void run(async signal => {
    const config = await request<ScanConfig>(path, {}, signal)
    if (!signal.aborted) apply(config)
  })
}

function search() {
  const term = query.value.trim()
  if (!term) return
  void run(async signal => {
    markets.value = []
    searched.value = false
    const results = await request<Market[]>(`${path}/markets?${new URLSearchParams({ q: term })}`, {}, signal)
    if (signal.aborted) return
    markets.value = results
    searched.value = true
  })
}

function add(market: Market) {
  if (!saved.value || enabledCount.value >= saved.value.limit || entries.value.some(entry => entry.symbol === market.symbol)) return
  entries.value.push({ symbol: market.symbol, enabled: true, market, lastCompleteWindow: null })
  notice.value = ''
}

function save() {
  const config = saved.value
  if (!config || !dirty.value || enabledCount.value > config.limit) return
  void run(async signal => {
    const refreshed = await request<ScanConfig>(path, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ version: config.version, entries: entries.value.map(({ symbol, enabled }) => ({ symbol, enabled })) }),
    }, signal)
    if (!signal.aborted) {
      apply(refreshed)
      emit('saved', refreshed.entries.filter(entry => entry.enabled).map(entry => entry.symbol))
      notice.value = '扫描名单已保存，从下一轮采集生效。'
    }
  })
}

onMounted(load)
onUnmounted(() => {
  const current = controller
  controller = undefined
  current?.abort()
})
</script>

<template>
  <section class="panel scan-range">
    <div class="section-heading">
      <div>
        <h2>扫描范围</h2>
        <p v-if="saved" class="note">已选启用 {{ enabledCount }} / {{ saved.limit }} 个合约 · 保存后下一轮采集生效</p>
      </div>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="notice" class="success" role="status">{{ notice }}</p>
    <p v-if="busy" role="status">正在处理扫描名单…</p>
    <button v-if="!saved && !busy" type="button" @click="load">重新读取名单</button>
    <template v-if="saved">
      <p v-if="!entries.length" class="note">扫描名单为空。搜索永续合约后添加。</p>
      <div v-else class="provider-table">
        <table>
          <thead><tr><th>合约</th><th>交易所</th><th>启用</th><th>采集状态</th><th>最近可判定窗口（UTC+8）</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="entry in entries" :key="entry.symbol">
              <td>{{ entry.symbol }}</td><td>{{ entry.market?.exchange || '—' }}</td>
              <td><input v-model="entry.enabled" type="checkbox" :aria-label="`启用 ${entry.symbol}`"
                :disabled="busy || (!entry.enabled && enabledCount >= saved.limit)" @change="notice = ''" /></td>
              <td>{{ state(entry) }}</td><td>{{ lastComplete(entry) }}</td>
              <td><button type="button" :aria-label="`移除 ${entry.symbol}`" :disabled="busy"
                @click="entries = entries.filter(item => item.symbol !== entry.symbol); notice = ''">移除</button></td>
            </tr>
          </tbody>
        </table>
      </div>
      <form class="scan-search" @submit.prevent="search">
        <label for="scan-query">搜索 USDT 永续合约</label>
        <input id="scan-query" v-model="query" maxlength="80" placeholder="例如 BTW 或 SOL" :disabled="busy"
          @input="markets = []; searched = false" />
        <button type="submit" :disabled="busy || !query.trim()">搜索</button>
      </form>
      <p v-if="searched && !markets.length" class="note">当前目录中没有匹配的合约。供应商目录随采集更新。</p>
      <ul v-if="markets.length" class="scan-matches">
        <li v-for="market in markets" :key="market.symbol">
          <span>{{ market.asset }}/{{ market.quote }} · {{ market.exchange }} · {{ market.symbol }}</span>
          <button v-if="!entries.some(entry => entry.symbol === market.symbol)" type="button"
            :disabled="busy || enabledCount >= saved.limit" :aria-label="`添加 ${market.symbol}`" @click="add(market)">添加</button>
          <small v-else class="muted">已在名单</small>
        </li>
      </ul>
      <div class="settings-actions">
        <span class="muted">{{ dirty ? '有未保存修改' : '' }}</span>
        <div class="test-actions">
          <button v-if="dirty || error" type="button" :disabled="busy" @click="load">{{ dirty ? '放弃修改并重新读取' : '重新读取名单' }}</button>
          <button type="button" class="primary-button" :disabled="busy || !dirty" @click="save">保存扫描范围</button>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.scan-search { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin-top: 18px; }
.scan-matches { padding: 0; list-style: none; display: grid; gap: 8px; }
.scan-matches li { display: flex; align-items: center; justify-content: space-between; gap: 12px; overflow-wrap: anywhere; }
</style>
