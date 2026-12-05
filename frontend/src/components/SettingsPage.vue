<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import IntegrationSettings from './IntegrationSettings.vue'

const route = ref(window.location.hash)
const tabs = [
  { key: 'telegram', title: 'Telegram 机器人', description: '通知配置与测试', icon: '↗' },
  { key: 'ai', title: 'AI 模型', description: '信号分析配置与测试', icon: '✧' },
]
const active = computed(() => route.value.split('/')[2] === 'ai' ? 'ai' : 'telegram')
function updateRoute() { route.value = window.location.hash }
onMounted(() => window.addEventListener('hashchange', updateRoute))
onUnmounted(() => window.removeEventListener('hashchange', updateRoute))
</script>
<template>
  <section class="settings-page">
    <div class="page-heading"><h1>设置</h1></div>
    <div class="settings-layout">
      <nav class="settings-nav" aria-label="设置分类"><a v-for="tab in tabs" :key="tab.key" :href="`#/settings/${tab.key}`" :class="{ active: active === tab.key }" :aria-current="active === tab.key ? 'page' : undefined"><span aria-hidden="true">{{ tab.icon }}</span><div><strong>{{ tab.title }}</strong><small>{{ tab.description }}</small></div></a></nav>
      <div class="settings-main">
        <IntegrationSettings :key="active" :kind="active" />
      </div>
    </div>
  </section>
</template>
