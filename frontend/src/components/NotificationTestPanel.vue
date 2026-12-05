<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { panelFetch } from '../api/session'

type Thresholds = { symbol: string; volume: number; oiPercent: number }
type TestStatus = { state: string; thresholds: Thresholds; expiresAt: string; matchedWindow: string | null }
type TestView = { symbols: string[]; test: TestStatus | null }
type Preview = { thresholds: Thresholds; evaluated: number; matches: number }

const emit = defineEmits<{ queued: [] }>()
const endpoint = '/api/v1/signals/notification-test'
const symbols = ref<string[]>([])
const symbol = ref('')
const volume = ref<number | string>(0.5)
const oiPercent = ref<number | string>(0.1)
const status = ref<TestStatus | null>(null)
const preview = ref<Preview | null>(null)
const busy = ref(false)
const error = ref('')
const armed = computed(() => status.value?.state === 'ARMED')
const states: Record<string, string> = {
  ARMED: '等待实时命中', QUEUED: '测试已入队，请在采集记录查看 Telegram 发送状态',
  EXPIRED: '测试已到期', CANCELLED: '测试已取消',
  SKIPPED: '未入队，Telegram 配置可能已变更',
}
const format = new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'short' })
let request: AbortController | undefined
let timer: ReturnType<typeof setInterval> | undefined

watch([symbol, volume, oiPercent], () => { preview.value = null })

async function run<T>(method: string, apply: (response: T) => void, body?: Thresholds, suffix = '') {
  if (busy.value) return
  const current = new AbortController()
  request = current
  busy.value = true
  error.value = ''
  const timeout = setTimeout(() => current.abort(), 8000)
  try {
    const response = await panelFetch(endpoint + suffix, {
      method, signal: current.signal, cache: 'no-store',
      ...(body ? { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : {}),
    })
    if (!response.ok) {
      const result = await response.json().catch(() => null)
      throw new Error(result?.message || `通知测试接口返回 HTTP ${response.status}`)
    }
    const result: T = await response.json()
    if (request === current && !current.signal.aborted) apply(result)
  } catch (e) {
    if (request === current) error.value = current.signal.aborted ? '请求超时，请刷新测试状态。'
      : e instanceof Error ? e.message : '操作失败'
  } finally {
    clearTimeout(timeout)
    if (request === current) {
      request = undefined
      busy.value = false
    }
  }
}

function load() {
  void run<TestView>('GET', data => {
    const previous = status.value?.state
    status.value = data.test
    symbols.value = data.symbols
    if (!symbols.value.includes(symbol.value)) {
      symbol.value = symbols.value.find(item => item.startsWith('BTWUSDT')) ?? symbols.value[0] ?? ''
    }
    if (previous === 'ARMED' && status.value?.state === 'QUEUED') emit('queued')
  })
}

function previewRule() {
  preview.value = null
  void run<Preview>('POST', data => { preview.value = data },
    { symbol: symbol.value, volume: Number(volume.value), oiPercent: Number(oiPercent.value) }, '/preview')
}

function arm() {
  if (!preview.value?.matches) return
  void run<TestStatus>('POST', data => { status.value = data; preview.value = null }, preview.value.thresholds)
}

function cancel() {
  void run<TestView>('DELETE', data => { status.value = data.test })
}

onMounted(() => {
  load()
  timer = setInterval(() => { if (armed.value) load() }, 10000)
})
onUnmounted(() => {
  clearInterval(timer)
  const current = request
  request = undefined
  current?.abort()
})
</script>

<template>
  <div class="test-panel">
    <p class="note">测试持续 30 分钟。首条额外的实时命中会发送一条标记为「测试」的 Telegram 通知，正式 v1 规则照常运行。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="status" role="status">
      {{ states[status.state] }} · {{ status.thresholds.symbol }} · {{ status.thresholds.volume }} 倍 / {{ status.thresholds.oiPercent }}%
      <template v-if="armed"> · 截止 {{ format.format(new Date(status.expiresAt)) }}（UTC+8）</template>
      <template v-if="status.matchedWindow"> · 窗口 {{ format.format(new Date(status.matchedWindow)) }}（UTC+8）</template>
    </p>
    <div v-if="armed" class="test-actions">
      <button type="button" :disabled="busy" @click="load">刷新测试状态</button>
      <button type="button" :disabled="busy" @click="cancel">取消测试</button>
    </div>
    <template v-else>
      <form v-if="symbols.length" @submit.prevent="previewRule">
        <fieldset class="test-fields" :disabled="busy">
          <label>测试合约 <select v-model="symbol"><option v-for="item in symbols" :key="item">{{ item }}</option></select></label>
          <label>成交量倍数 <input v-model.number="volume" type="number" min="0.1" max="2" step="0.01" required /></label>
          <label>OI 变化绝对值（%） <input v-model.number="oiPercent" type="number" min="0.01" max="5" step="0.01" required /></label>
          <button type="submit">预览最近 24 小时</button>
        </fieldset>
      </form>
      <button v-else-if="!busy" type="button" @click="load">重新读取扫描合约</button>
      <div v-if="preview">
        <p role="status">可判定 {{ preview.evaluated }} 个窗口 · 额外命中 {{ preview.matches }} 个</p>
        <button type="button" :disabled="busy || !preview.matches" @click="arm">启用测试并等待 Telegram 通知</button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.test-panel { margin-block: 12px; }
.test-fields { display: flex; flex-wrap: wrap; align-items: center; gap: 10px 16px; padding: 0; border: 0; }
.test-fields label { display: flex; align-items: center; gap: 6px; }
.test-fields input { width: 7rem; }
</style>
