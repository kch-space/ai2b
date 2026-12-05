<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import Dashboard from './components/Dashboard.vue'
import SignalHistoryPage from './components/SignalHistoryPage.vue'
import SettingsPage from './components/SettingsPage.vue'
import MarketProviders from './components/MarketProviders.vue'
import { getHealth, type HealthResponse } from './api/health'

function currentRoute() {
  const hash = window.location.hash
  if (hash === '#/markets' || hash === '#/alerts' || /^#\/market\/(BTCUSDT|ETHUSDT)$/.test(hash)) {
    window.history.replaceState(window.history.state, '', '#/providers')
    return '#/providers'
  }
  return hash
}
const route = ref(currentRoute())
const section = computed(() => route.value === '#/providers' ? 'providers'
  : route.value === '#/signals' ? 'signals' : /^#\/settings(?:\/|$)/.test(route.value) ? 'settings'
    : ['', '#', '#/'].includes(route.value) ? 'home' : 'missing')
const nav = [{ key: 'home', href: '#/', label: '概览', icon: '◫' },
  { key: 'providers', href: '#/providers', label: '数据源', icon: '◈' }, { key: 'signals', href: '#/signals', label: '信号历史', icon: '◎' }, { key: 'settings', href: '#/settings', label: '设置', icon: '⚙' }]
function updateRoute() { route.value = currentRoute() }
const state = ref<'loading' | 'ready' | 'error'>('loading')
const health = ref<HealthResponse | null>(null)
const error = ref('')
let controller: AbortController | null = null
let disposed = false
const checkedAt = computed(() => health.value ? new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', dateStyle: 'short', timeStyle: 'medium',
}).format(new Date(health.value.timestamp)) : '—')
async function checkBackend() {
  controller?.abort()
  const current = new AbortController(); controller = current
  state.value = 'loading'; health.value = null; error.value = ''
  const timeout = setTimeout(() => current.abort(), 5000)
  try {
    const result = await getHealth(current.signal)
    if (!disposed && controller === current) { health.value = result; state.value = 'ready' }
  } catch (cause) {
    if (!disposed && controller === current) {
      error.value = current.signal.aborted ? '请求超时，请确认后端已启动后重试。' : cause instanceof Error ? cause.message : '无法连接后端，请稍后重试。'
      state.value = 'error'
    }
  } finally { clearTimeout(timeout); if (controller === current) controller = null }
}
onMounted(() => { void checkBackend(); window.addEventListener('hashchange', updateRoute) })
onUnmounted(() => { disposed = true; controller?.abort(); window.removeEventListener('hashchange', updateRoute) })
</script>

<template>
  <div class="workspace">
    <aside class="sidebar">
      <a class="brand" href="#/" aria-label="ai2b 首页"><span class="brand-mark">a2</span><span>ai2b<small>CRYPTO INTELLIGENCE</small></span></a>
      <p class="sidebar-label">工作空间</p>
      <nav class="primary-nav" aria-label="主导航">
        <a v-for="item in nav" :key="item.key" :href="item.href" :class="{ active: section === item.key }" :aria-current="section === item.key ? 'page' : undefined"><span aria-hidden="true">{{ item.icon }}</span>{{ item.label }}</a>
      </nav>
    </aside>
    <div class="workspace-body">
      <header class="workspace-header">
        <span class="breadcrumb">工作空间 <span>/</span> {{ nav.find(n => n.key === section)?.label ?? '页面' }}</span>
        <div class="session-actions">
        <details class="connection-popover">
          <summary><span class="status-dot" :class="state" aria-hidden="true"></span>{{ state === 'ready' ? '后端服务已连接' : state === 'loading' ? '正在检查后端服务…' : '后端暂不可用' }}</summary>
          <div class="connection-content">
            <p v-if="error" class="error" role="alert">{{ error }}</p>
            <dl v-if="health" class="metadata"><div><dt>服务</dt><dd>{{ health.service }}</dd></div><div><dt>检查时间（UTC+8）</dt><dd>{{ checkedAt }}</dd></div><div class="wide"><dt>请求 ID</dt><dd class="mono">{{ health.requestId }}</dd></div></dl>
            <p class="note">仅检测应用可用性，不代表行情采集、数据库或通知渠道已连接。</p>
            <button data-testid="check-backend" :disabled="state === 'loading'" @click="checkBackend">重新检测</button>
          </div>
        </details>
        <slot name="session" />
        </div>
      </header>
      <main class="page-content">
        <Dashboard v-if="section === 'home'" />
        <MarketProviders v-else-if="section === 'providers'" />
        <SignalHistoryPage v-else-if="section === 'signals'" />
        <SettingsPage v-else-if="section === 'settings'" />
        <section v-else class="panel"><h1>页面不存在</h1><p class="note">该地址尚未提供功能。</p><a class="text-link" href="#/">返回概览 →</a></section>
      </main>
    </div>
  </div>
</template>
