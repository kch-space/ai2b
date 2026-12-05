export const sessionExpired = 'ai2b-session-expired'
const prefix = '/api/v1/auth'
let csrfToken = ''

async function challenge() {
  const response = await fetch(prefix + '/csrf', { cache: 'no-store', signal: AbortSignal.timeout(5000) })
  if (!response.ok) throw new Error('无法读取登录状态，请确认后端已启动。')
  const data = await response.json() as { token: string; configured: boolean }
  if (typeof data.token !== 'string' || typeof data.configured !== 'boolean') {
    throw new Error('登录接口响应异常，请确认后端已更新。')
  }
  csrfToken = data.token
  return data.configured
}

export async function checkSession() {
  const configured = await challenge()
  if (!configured) return 'unconfigured'
  const response = await fetch(prefix + '/session', { cache: 'no-store', signal: AbortSignal.timeout(5000) })
  if (response.status === 204) return 'authenticated'
  if (response.status === 401) return 'signed-out'
  throw new Error('无法确认当前会话状态。')
}

export async function signIn(username: string, password: string) {
  if (!await challenge()) throw new Error('请先配置管理员密码哈希。')
  const response = await fetch(prefix + '/login', {
    method: 'POST',
    headers: { 'X-CSRF-TOKEN': csrfToken },
    body: new URLSearchParams({ username, password }),
    signal: AbortSignal.timeout(8000),
  })
  if (response.status === 401) throw new Error('用户名或密码错误。')
  if (response.status === 429) throw new Error('尝试次数过多，请稍后重试。')
  if (response.status !== 204) throw new Error('登录失败，请刷新后重试。')
  if (await checkSession() !== 'authenticated') throw new Error('会话未建立，请检查浏览器 Cookie 设置。')
}

export async function signOut() {
  await challenge()
  const response = await fetch(prefix + '/logout', {
    method: 'POST', headers: { 'X-CSRF-TOKEN': csrfToken }, signal: AbortSignal.timeout(5000),
  })
  if (response.status !== 204) throw new Error('退出失败，请重试。')
  csrfToken = ''
}

export async function panelFetch(path: string, options: RequestInit = {}) {
  if (csrfToken && !['GET', 'HEAD', 'OPTIONS'].includes(options.method ?? 'GET')) {
    const headers = new Headers(options.headers)
    headers.set('X-CSRF-TOKEN', csrfToken)
    options = { ...options, headers }
  }
  const response = await fetch(path, options)
  if (response.status === 401) {
    csrfToken = ''
    window.dispatchEvent(new Event(sessionExpired))
  }
  return response
}
