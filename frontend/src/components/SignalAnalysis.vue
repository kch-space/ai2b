<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { analyzeSignal, getIntegrations, type IntegrationConfig, type SignalAnalysis } from '../api/integrations'

const props = defineProps<{ symbol: string; ruleVersion: number; windowStart: string }>()
const target = ref<IntegrationConfig | null>(null)
const report = ref<SignalAnalysis | null>(null)
const busy = ref(false)
const error = ref('')
let request: AbortController | undefined

async function run(timeoutMs: number, action: (signal: AbortSignal) => Promise<void>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const current = new AbortController()
  request = current
  const timeout = setTimeout(() => current.abort(), timeoutMs)
  try {
    await action(current.signal)
  } catch (e) {
    if (request === current) {
      error.value = current.signal.aborted ? '请求超时。若已确认调用，服务商可能已处理请求。'
        : e instanceof Error ? e.message : '无法读取 AI 分析'
    }
  } finally {
    clearTimeout(timeout)
    if (request === current) {
      request = undefined
      busy.value = false
    }
  }
}

function prepare() {
  void run(8000, async signal => {
    const { ai } = await getIntegrations(signal)
    if (!ai.enabled || !ai.secretConfigured) throw new Error('请在设置中配置并启用 AI 信号分析。')
    if (!signal.aborted) target.value = ai
  })
}

function generate() {
  const config = target.value
  if (!config) return
  target.value = null
  const { symbol, ruleVersion, windowStart } = props
  void run(25000, async signal => {
    const result = await analyzeSignal({ symbol, ruleVersion, windowStart }, config.version, signal)
    if (!signal.aborted) report.value = result
  })
}

onUnmounted(() => {
  const current = request
  request = undefined
  current?.abort()
})
</script>

<template>
  <div class="signal-analysis">
    <button type="button" :disabled="busy || !!target" @click="prepare">
      {{ report ? '重新生成 AI 分析' : '生成 AI 分析' }}
    </button>
    <p v-if="busy" role="status">正在处理 AI 分析请求…</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
    <div v-if="target" role="group" aria-label="确认调用模型">
      <p>将当前窗口的信号判定、成交量和 OI 证据发送至 {{ target.settings.baseUrl }}，由 {{ target.settings.model }} 分析。此调用可能产生费用。</p>
      <div class="test-actions">
        <button type="button" @click="target = null">取消</button>
        <button type="button" class="primary-button" @click="generate">确认调用</button>
      </div>
    </div>
    <div v-if="report" class="analysis-report">
      <p class="note">{{ report.model }} · {{ new Date(report.generatedAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) }}（UTC+8）</p>
      <div class="ai-reply">{{ report.reply }}</div>
    </div>
  </div>
</template>

<style scoped>
.signal-analysis { margin-top: 12px; width: min(28rem, 70vw); overflow-wrap: anywhere; }
.analysis-report { margin-top: 12px; }
.ai-reply { white-space: pre-wrap; }
</style>
