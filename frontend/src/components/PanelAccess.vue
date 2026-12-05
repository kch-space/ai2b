<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import App from '../App.vue'
import { checkSession, sessionExpired, signIn, signOut } from '../api/session'

const access = ref<'checking' | 'authenticated' | 'signed-out' | 'unconfigured' | 'unavailable'>('checking')
const username = ref('')
const password = ref('')
const error = ref('')
const busy = ref(false)

async function check() {
  access.value = 'checking'
  error.value = ''
  try {
    access.value = await checkSession()
  } catch (cause) {
    access.value = 'unavailable'
    error.value = cause instanceof Error ? cause.message : '无法连接登录服务。'
  }
}

function expire() {
  if (access.value !== 'authenticated') return
  access.value = 'signed-out'
  error.value = '会话已结束，请重新登录。'
}

async function login() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await signIn(username.value, password.value)
    access.value = 'authenticated'
  } catch (cause) {
    error.value = cause instanceof Error ? cause.message : '登录失败，请重试。'
  } finally {
    password.value = ''
    busy.value = false
  }
}

async function logout() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await signOut()
    access.value = 'signed-out'
  } catch {
    error.value = '退出失败，请重试。'
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  window.addEventListener(sessionExpired, expire)
  void check()
})
onUnmounted(() => window.removeEventListener(sessionExpired, expire))
</script>

<template>
  <App v-if="access === 'authenticated'">
    <template #session>
      <span v-if="error" class="error" role="alert">{{ error }}</span>
      <button :disabled="busy" @click="logout">退出登录</button>
    </template>
  </App>
  <main v-else class="sign-in">
    <section class="panel sign-in-card" aria-labelledby="sign-in-title">
      <div class="brand"><span class="brand-mark">a2</span><span>ai2b</span></div>
      <h1 id="sign-in-title">登录监控面板</h1>
      <p v-if="access === 'checking'" role="status">正在检查会话…</p>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <form v-if="access === 'signed-out'" @submit.prevent="login">
        <label for="panel-username">用户名</label>
        <input id="panel-username" v-model.trim="username" autocomplete="username" required maxlength="128" :disabled="busy">
        <label for="panel-password">密码</label>
        <input id="panel-password" v-model="password" type="password" autocomplete="current-password" required maxlength="72" :disabled="busy">
        <button type="submit" :disabled="busy">{{ busy ? '正在登录…' : '登录' }}</button>
      </form>
      <template v-if="access === 'unconfigured' || access === 'unavailable'">
        <p v-if="access === 'unconfigured'" class="note">请在后端配置管理员密码哈希并重启服务。</p>
        <button @click="check">重新检查</button>
      </template>
    </section>
  </main>
</template>

<style scoped>
.sign-in { min-height: 100vh; display: grid; place-items: center; padding: 24px; }
.sign-in-card { width: min(100%, 420px); }
h1 { font-size: 26px; margin: 24px 0; letter-spacing: -.4px; }
form { display: grid; gap: 10px; }
form label { font-size: 13px; }
form input { width: 100%; margin-bottom: 8px; }
form button, .sign-in-card > button { margin-top: 12px; }
</style>
