import { flushPromises, mount } from '@vue/test-utils'
import type { VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import App from '../src/App.vue'

// Simulated application metadata only; never a production market-data source.
const fixture = {
  status: 'UP', service: 'test-backend',
  timestamp: '2026-11-25T00:00:00Z', requestId: 'test-request',
}
let wrapper: VueWrapper | undefined

afterEach(() => {
  wrapper?.unmount()
  wrapper = undefined
  window.history.replaceState(null, '', '/')
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('application home', () => {
  it('shows loading without inventing a connected state', () => {
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})))
    wrapper = mount(App, { global: { stubs: { Dashboard: true, SettingsPage: true } } })
    expect(wrapper.text()).toContain('正在检查后端服务')
    expect(wrapper.get('button').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).not.toContain('后端服务已连接')
  })

  it('shows successful metadata and links to data sources', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify(fixture))))
    wrapper = mount(App, { global: { stubs: { Dashboard: true, SettingsPage: true } } })
    await flushPromises()
    expect(wrapper.text()).toContain('后端服务已连接')
    expect(wrapper.text()).toContain('test-backend')
    expect(wrapper.text()).toContain('test-request')
    expect(wrapper.findComponent({ name: 'Dashboard' }).exists()).toBe(true)
    expect(wrapper.find('nav a[href="#/providers"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('不代表行情采集、数据库或通知渠道已连接')
  })

  it('shows failure and can retry successfully', async () => {
    const fetchMock = vi.fn()
      .mockRejectedValueOnce(new Error('网络不可用'))
      .mockResolvedValueOnce(new Response(JSON.stringify(fixture)))
    vi.stubGlobal('fetch', fetchMock)
    wrapper = mount(App, { global: { stubs: { Dashboard: true, SettingsPage: true } } })
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('网络不可用')
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('后端服务已连接')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(fetchMock).toHaveBeenCalledTimes(2)
  })

  it('turns a timed-out request into a retryable error', async () => {
    vi.useFakeTimers()
    vi.stubGlobal('fetch', vi.fn((_url, options: RequestInit) => new Promise((_resolve, reject) => {
      options.signal?.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
    })))
    wrapper = mount(App, { global: { stubs: { Dashboard: true, SettingsPage: true } } })
    await vi.advanceTimersByTimeAsync(5000)
    expect(wrapper.get('[role="alert"]').text()).toContain('请求超时')
    expect(wrapper.get('button').attributes('disabled')).toBeUndefined()
  })

  it('cancels the pending request on unmount', () => {
    let signal: AbortSignal | undefined
    vi.stubGlobal('fetch', vi.fn((_url, options: RequestInit) => {
      signal = options.signal as AbortSignal
      return new Promise(() => {})
    }))
    wrapper = mount(App, { global: { stubs: { Dashboard: true, SettingsPage: true } } })
    wrapper.unmount()
    wrapper = undefined
    expect(signal?.aborted).toBe(true)
  })
  it.each(['#/market/BTCUSDT', '#/market/ETHUSDT', '#/markets', '#/alerts'])('redirects the retired route %s to data sources', (hash) => {
    window.history.replaceState(null, '', '/' + hash)
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(JSON.stringify(fixture))))
    wrapper = mount(App, { global: { stubs: { MarketProviders: true } } })
    expect(window.location.hash).toBe('#/providers')
    expect(wrapper.findComponent({ name: 'MarketProviders' }).exists()).toBe(true)
    expect(wrapper.find('a[href="#/markets"]').exists()).toBe(false)
  })

  it('opens settings subroutes and highlights settings', () => {
    window.history.replaceState(null, '', '/#/settings/ai')
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})))
    wrapper = mount(App, { global: { stubs: { SettingsPage: true, Dashboard: true } } })
    expect(wrapper.findComponent({ name: 'SettingsPage' }).exists()).toBe(true)
    expect(wrapper.get('nav a[href="#/settings"]').attributes('aria-current')).toBe('page')
  })
  it('shows an honest not-found page for unsupported routes', () => {
    window.history.replaceState(null, '', '/#/unknown')
    vi.stubGlobal('fetch', vi.fn(() => new Promise(() => {})))
    wrapper = mount(App)
    expect(wrapper.text()).toContain('页面不存在')
    expect(wrapper.findComponent({ name: 'Dashboard' }).exists()).toBe(false)
  })

})
