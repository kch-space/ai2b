<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { getIntegrations, saveIntegration, testIntegration, type IntegrationConfig, type IntegrationKind, type IntegrationOverview, type IntegrationResult, type TelegramChat } from '../api/integrations'
import { validateBaseUrl, validateTelegram, validateAI } from '../settings/integrationValidation'
const props = defineProps<{ kind: IntegrationKind }>()
const overview = ref<IntegrationOverview | null>(null)
const config = ref<IntegrationConfig | null>(null)
const settings = ref<Record<string, string | boolean>>({})
const secret = ref('')
const enabled = ref(false)
const loading = ref(false)
const busy = ref(false)
const dirty = ref(false)
const error = ref('')
const notice = ref('')
const result = ref<IntegrationResult | null>(null)
const pending = ref<string | null>(null)
const localErrors = ref<string[]>([])
const telegram = computed(() => props.kind === 'telegram')
const title = computed(() => telegram.value ? 'Telegram 机器人' : 'AI 模型')
const keyLabel = computed(() => telegram.value ? 'Bot Token' : 'API Key')
const editing = ref(false)
const configured = computed(() => !!config.value?.secretConfigured
  && !!config.value.settings[telegram.value ? 'chatId' : 'model'])
const feature = computed(() => telegram.value ? '实时通知' : '手动分析')
const toggleLabel = computed(() => `${config.value?.enabled ? '关闭' : '开启'}${feature.value}`)
function closeEditor() {
  if (!config.value) return
  apply(config.value)
  result.value = null
  error.value = ''
  notice.value = ''
  localErrors.value = []
  editing.value = false
}

let controller: AbortController | null = null
let disposed = false
let hydrating = false
function apply(value: IntegrationConfig) {
  hydrating = true; config.value = value; settings.value = { ...value.settings }; enabled.value = value.enabled
  secret.value = ''; dirty.value = false
  queueMicrotask(() => { hydrating = false })
}
watch([settings, enabled, secret], () => { if (!hydrating) { dirty.value = true; result.value = null; notice.value = ''; localErrors.value = [] } }, { deep: true })
async function load() {
  result.value = null; pending.value = null
  controller?.abort(); const current = new AbortController(); controller = current; loading.value = true; error.value = ''
  const timeout = setTimeout(() => current.abort(), 8000)
  try { const value = await getIntegrations(current.signal); if (!disposed && controller === current) { overview.value = value; apply(value[props.kind]) } }
  catch (e) { if (!disposed && controller === current) error.value = current.signal.aborted ? '读取超时，请确认后端已启动。' : e instanceof Error ? e.message : '配置读取失败' }
  finally { clearTimeout(timeout); if (controller === current) { controller = null; loading.value = false } }
}
function validate() {
  localErrors.value = validateAI({ baseUrl: String(settings.value.baseUrl ?? ''), model: String(settings.value.model ?? ''),
    temperature: String(settings.value.temperature ?? ''), maxTokens: String(settings.value.maxTokens ?? '') },
    secret.value || (config.value?.secretConfigured ? 'stored-secret-placeholder' : ''))
  if (!localErrors.value.length) notice.value = '本地格式校验通过；密钥有效性需实际连接测试。'
}
function askSave() {
  error.value = ''; notice.value = ''; result.value = null
  if (!config.value) return
  if (telegram.value) {
    const token = secret.value || (config.value.secretConfigured ? '123456789:placeholderstoredsecret' : '')
    if (token || enabled.value) {
      const [problem] = validateTelegram(token, String(settings.value.chatId ?? ''), enabled.value)
      if (problem) { error.value = problem; return }
    }
  } else {
    const problem = validateBaseUrl(String(settings.value.baseUrl))
    if (problem) { error.value = problem; return }
  }
  pending.value = 'save'
}
function askTest(action: string) { if (config.value?.secretConfigured && !dirty.value && !busy.value && !loading.value) { pending.value = action; error.value = ''; result.value = null } }
const confirmation = computed(() => {
  if (pending.value === 'toggle') return telegram.value
    ? `确认${toggleLabel.value}？保存会取消旧配置下尚未发送的通知。`
    : `确认${toggleLabel.value}？每次分析仍由你在信号历史里确认调用。`
  if (pending.value === 'remove-key') return telegram.value
    ? '删除 Bot Token 会关闭 Telegram 通知。确认删除？'
    : '删除后会关闭 AI 信号分析。确认删除？'
  if (pending.value === 'save') {
    if (!telegram.value) return '保存 AI 模型配置和输入的新密钥。确认保存？'
    if (enabled.value) return `保存后启用真实 Telegram 预警，后续符合通知级别的实时命中会发往 Chat ID ${settings.value.chatId}。旧版本待发送任务会取消，已发起网络请求不能保证撤回。确认？`
    return `接收 Chat ID：${settings.value.chatId || '尚未绑定'}。此操作不调用外部服务；Telegram 旧版本待发送任务会取消。确认保存？`
  }
  if (pending.value === 'chats') return '将使用已保存 Token 请求 Telegram getMe 和 getUpdates，读取最早 100 条待处理更新，筛选 /start 会话。不会确认消费更新、删除 webhook、发送消息或自动绑定；请勿与其他收消息程序同时使用。确认联网？'
  if (pending.value === 'send') return `将向 Chat ID ${config.value?.settings.chatId} 真实发送一条测试消息（即使自动通知未启用）。确认接收人并发送？`
  if (pending.value === 'reply') return '将发送固定测试提示词给已保存的模型，可能产生服务商费用；不包含行情数据。确认调用？'
  return telegram.value ? '将使用已保存 Token 请求 Telegram getMe 验证机器人身份，不发送消息。确认联网？' : '将请求已配置服务商的模型列表，发送 API Key 鉴权。确认联网？'
})
async function execute() {
  const action = pending.value; if (!action || !config.value) return
  pending.value = null; busy.value = true; error.value = ''; notice.value = ''
  const current = new AbortController(); controller = current
  const timeout = setTimeout(() => current.abort(), action === 'chats' ? 45000 : 25000)
  try {
    if (action === 'save' || action === 'remove-key' || action === 'toggle') {
      const removing = action === 'remove-key'
      const toggling = action === 'toggle'
      const saved = await saveIntegration(props.kind, {
        version: config.value.version,
        enabled: !removing && (toggling ? !config.value.enabled : enabled.value),
        settings: action === 'save' ? settings.value : config.value.settings,
        ...(action === 'save' && secret.value.trim() ? { secret: secret.value.trim() } : {}),
        clearSecret: removing,
      }, current.signal)
      if (!disposed && controller === current) {
        apply(saved)
        if (removing) editing.value = false
        notice.value = removing ? `${keyLabel.value} 已删除。`
          : toggling ? `${feature.value}已${saved.enabled ? '开启' : '关闭'}。` : '服务端配置已保存；未进行外部测试。'
      }
    } else {
      const response = await testIntegration(props.kind, action, config.value.version, current.signal)
      if (!disposed && controller === current) result.value = response
    }
    const latest = await getIntegrations(current.signal)
    if (!disposed && controller === current) {
      overview.value = latest
      if (action === 'chats' && latest[props.kind].version !== config.value.version) {
        result.value = null; error.value = '配置已变更，请刷新后重新获取 Chat ID。'
      }
    }
  } catch (e) {
    if (!disposed && controller === current) {
      if (action === 'chats') result.value = null
      error.value = current.signal.aborted ? '请求超时，外部操作结果可能未知。请先核对审计/目标消息，不要盲目重发。' : e instanceof Error ? e.message : '操作失败'
    }
  }
  finally { clearTimeout(timeout); if (controller === current) { controller = null; busy.value = false }; secret.value = '' }
}
async function chooseChat(chat: TelegramChat) {
  if (busy.value || loading.value || dirty.value || !result.value?.chats?.some(c => c.chatId === chat.chatId)) return
  settings.value.chatId = chat.chatId
  result.value = null
  await nextTick()
  notice.value = `已选择 ${chat.title}（Chat ID ${chat.chatId}），请核对后保存服务端配置；仅填入表单，通知开关保持原状。`
}
onMounted(() => { void load() })
onUnmounted(() => { disposed = true; controller?.abort(); secret.value = '' })
</script>
<template>
  <section class="panel settings-card">
    <div class="section-heading">
      <div>
        <h2>{{ title }}</h2>
        <p v-if="!configured || editing" class="note">{{ telegram ? '服务端配置 · 默认关闭 · 真实测试需明确确认' : '模型配置用于连接测试和手动信号分析' }}</p>
      </div>
      <div class="test-actions integration-heading-actions">
        <span v-if="config" class="integration-status" :class="{ enabled: config.enabled }">
          {{ feature }}{{ config.enabled ? '已启用' : '未启用' }}
        </span>
        <button v-if="!configured || editing || error" :disabled="busy || loading || dirty" @click="load">刷新配置</button>
      </div>
    </div>
    <p v-if="loading" role="status">正在读取服务端配置…</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <button v-if="!config && !loading" @click="load">重试读取</button>
    <template v-if="config">
      <div v-if="configured && !editing" class="integration-summary">
        <p class="note">{{ telegram ? `接收 Chat ID ${config.settings.chatId}` : config.settings.model }}</p>
        <div class="test-actions">
          <button type="button" class="primary-button" :disabled="busy || loading" @click="pending = 'toggle'">{{ toggleLabel }}</button>
          <button type="button" :disabled="busy || loading" @click="editing = true">编辑配置</button>
          <button type="button" class="integration-remove" :disabled="busy || loading" @click="pending = 'remove-key'">删除 {{ keyLabel }}</button>
        </div>
      </div>
      <form v-show="!configured || editing" @submit.prevent="askSave">
        <fieldset :disabled="busy || loading" class="integration-fields">
          <div class="settings-field"><label :for="telegram ? 'telegram-token' : 'ai-key'">{{ telegram ? 'Bot Token' : 'API Key' }} <span class="field-badge">{{ config.secretConfigured ? '服务端已保存' : '尚未保存' }}</span></label><input :id="telegram ? 'telegram-token' : 'ai-key'" v-model="secret" type="password" autocomplete="new-password" spellcheck="false" maxlength="500" :placeholder="config.secretConfigured ? '留空保留现有密钥，不回显明文' : '输入后保存在服务端'" /><small>密钥不存浏览器。输入新值替换；提交后或离开页面清空输入框。</small></div>
          <div v-if="(!configured || editing) && config.secretConfigured" class="test-actions">
            <button type="button" :disabled="dirty" @click="pending = 'remove-key'">删除 API Key</button>
          </div>
          <template v-if="telegram">
            <div class="integration-notice">
              <strong>通过 /start 绑定接收人</strong>
              <p v-if="!config.secretConfigured">请先保存 Bot Token，再获取 Chat ID。</p>
              <p v-else>在机器人会话发送 <code>/start</code> 后，获取并选择 Chat ID。还没打开机器人？先获取一次，结果会提供机器人链接。群组请发送 <code>/start@机器人用户名</code>。</p>
              <p v-if="settings.chatId">当前 Chat ID：{{ settings.chatId }}</p>
              <div class="test-actions">
                <button type="button" :disabled="dirty || !config.secretConfigured" @click="askTest('chats')">从 /start 获取 Chat ID</button>
              </div>
            </div>
            <label class="settings-check"><input v-model="enabled" type="checkbox" aria-label="启用真实 Telegram 预警" />启用实时信号 Telegram 通知</label>
            <details class="integration-audit">
              <summary>手动绑定与更多选项</summary>
              <div class="settings-field"><label for="chat-id">手动填写接收 Chat ID</label><input id="chat-id" v-model="settings.chatId" maxlength="64" autocomplete="off" /></div>
              <div class="test-actions">
                <button type="button" :disabled="dirty || !config.secretConfigured" @click="askTest('connect')">连接机器人</button>
              </div>
              <div class="settings-field"><label for="minimum-severity">最低通知级别</label><select id="minimum-severity" v-model="settings.minimumSeverity"><option value="P0">仅 P0 · 紧急</option><option value="P1">P1 及以上</option></select></div>
              <label class="settings-check"><input v-model="settings.includeEvidence" type="checkbox" />消息包含成交量倍数与 OI 变化</label>
            </details>
          </template>
          <template v-else>
            <div class="settings-field"><label for="ai-url">Base URL</label><input id="ai-url" v-model="settings.baseUrl" type="url" maxlength="500" autocomplete="off" /><small>公网服务使用 HTTPS，回环地址也支持 HTTP。</small></div>
            <div class="settings-field"><label for="ai-model">模型 ID</label><input id="ai-model" v-model="settings.model" maxlength="128" autocomplete="off" placeholder="填写实际 model ID" /></div>
            <div class="settings-field-grid"><div class="settings-field"><label for="ai-temperature">Temperature</label><input id="ai-temperature" v-model="settings.temperature" type="number" min="0" max="2" step="0.1" /></div><div class="settings-field"><label for="ai-tokens">Max tokens</label><input id="ai-tokens" v-model="settings.maxTokens" type="number" min="1" max="32768" /></div></div>
            <label class="settings-check"><input v-model="enabled" type="checkbox" />启用手动 AI 信号分析</label>
          </template>
          <div v-if="!telegram" class="test-box"><h3>配置检查与真实测试</h3><p class="note">测试使用服务端已保存版本。修改后请先保存，再测试；一次请求后至少间隔 10 秒。</p><div class="test-actions"><button type="button" data-testid="check-ai" @click="validate">校验模型参数</button><button type="button" :disabled="dirty || !config.secretConfigured" @click="askTest('connect')">连接测试</button><button type="button" :disabled="dirty || !config.secretConfigured" @click="askTest('reply')">测试模型回复</button></div><ul v-if="localErrors.length" role="alert" class="validation-errors"><li v-for="e in localErrors" :key="e">{{ e }}</li></ul></div>
          <div class="settings-actions"><span class="muted">{{ dirty ? '有未保存修改' : `服务端版本 v${config.version}` }}</span><div class="test-actions"><button v-if="telegram" type="button" :disabled="dirty || !config.secretConfigured || !config.settings.chatId" @click="askTest('send')">发送测试消息</button><button v-if="configured && editing" type="button" @click="closeEditor">{{ dirty ? '放弃修改' : '收起配置' }}</button><button type="submit" class="primary-button">{{ busy ? '处理中…' : '保存服务端配置' }}</button></div></div>
        </fieldset>
      </form>
      <p v-if="notice" role="status" class="success settings-feedback">{{ notice }}</p>
      <div v-if="result" role="status" class="settings-feedback"><p>{{ result.message }}</p><p v-if="result.botUsername">机器人：<a :href="`https://t.me/${result.botUsername}`" target="_blank" rel="noopener noreferrer">@{{ result.botUsername }} · 打开并发送 /start</a></p><p v-if="result.messageId">消息编号：{{ result.messageId }}</p><pre v-if="result.reply" class="ai-reply">{{ result.reply }}</pre></div>
      <div v-if="telegram && result?.chats?.length" class="telegram-chat-list" aria-label="待确认的 Telegram 会话">
        <article v-for="chat in result.chats" :key="chat.chatId" class="telegram-chat-candidate">
          <div><strong>{{ chat.title }}</strong><p>{{ chat.type === 'private' ? '私人会话' : '群组' }} · {{ chat.username ? `@${chat.username} · ` : '' }}Chat ID {{ chat.chatId }}</p><small>收到 /start：{{ new Date(chat.lastMessageAt).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai' }) }}（UTC+8）</small></div>
          <button type="button" :disabled="busy || loading || dirty" @click="chooseChat(chat)">使用此 Chat ID</button>
        </article>
      </div>
      <details v-if="(!configured || editing) && overview?.audit?.some(a => a.kind === config?.kind)" class="integration-audit"><summary>近期操作审计</summary><ul class="alert-history"><li v-for="a in overview.audit.filter(a => a.kind === config?.kind)" :key="a.id">{{ new Date(a.createdAt).toLocaleString('zh-CN', {timeZone:'Asia/Shanghai'}) }}（UTC+8） · {{ a.action }} · {{ a.outcome }} · {{ a.detail }}</li></ul></details>
      <p v-if="!configured || editing" class="settings-privacy">密钥以明文保存在服务端数据库。真实调用会将鉴权信息发送给所配置的服务商。</p>
    </template>
    <div v-if="pending" role="dialog" aria-modal="true" aria-labelledby="integration-confirm-title" class="confirm-overlay" @keydown.esc="pending = null"><div class="confirm-dialog"><h3 id="integration-confirm-title">确认{{ pending === 'save' ? '保存配置' : pending === 'toggle' ? toggleLabel : pending === 'remove-key' ? `删除 ${keyLabel}` : '外部操作' }}</h3><p>{{ confirmation }}</p><div class="test-actions"><button autofocus @click="pending = null">取消</button><button class="primary-button" @click="execute">确认{{ pending === 'save' ? '保存' : pending === 'toggle' ? toggleLabel : pending === 'remove-key' ? '删除' : '执行' }}</button></div></div></div>
  </section>
</template>

<style scoped>
.integration-summary { margin-top: 12px; }
.integration-remove { color: #f0aaa9; border-color: #754b50; background: transparent; }
.integration-heading-actions { align-items: center; margin-top: 0; }
.integration-status { display: inline-flex; align-items: center; gap: 6px; color: #a0b3c8; font-size: 11px; }
.integration-status::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: #8093aa; }
.integration-status.enabled::before { background: #75dfc7; }
</style>
