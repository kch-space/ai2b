<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
import { analyzeSignal, getIntegrations, type SignalAnalysis } from '../api/integrations'

const props = defineProps<{ symbol: string; ruleVersion: number; windowStart: string }>()
const report = ref<SignalAnalysis | null>(null)
const busy = ref(false)
const error = ref('')
let request: AbortController | undefined

async function generate() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  const current = new AbortController()
  request = current
  const timeout = setTimeout(() => current.abort(), 25000)
  try {
    const { ai } = await getIntegrations(current.signal)
    if (current.signal.aborted) return
    if (!ai.enabled || !ai.secretConfigured) throw new Error('请在设置中配置并启用 AI 信号分析。')
    const { symbol, ruleVersion, windowStart } = props
    const result = await analyzeSignal({ symbol, ruleVersion, windowStart }, ai.version, current.signal)
    if (!current.signal.aborted) report.value = result
  } catch (e) {
    if (request === current) {
      error.value = current.signal.aborted ? '请求超时，服务商可能已处理请求。'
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

onUnmounted(() => {
  const current = request
  request = undefined
  current?.abort()
})
</script>

<template>
  <div class="signal-analysis">
    <button type="button" :disabled="busy" @click="generate">
      {{ report ? '重新生成 AI 分析' : '生成 AI 分析' }}
    </button>
    <p v-if="busy" role="status">正在处理 AI 分析请求…</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>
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
