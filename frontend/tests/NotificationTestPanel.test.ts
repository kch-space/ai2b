import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import NotificationTestPanel from '../src/components/NotificationTestPanel.vue'

afterEach(() => vi.unstubAllGlobals())

it('previews the saved snapshot before arming the one-shot Telegram test', async () => {
  const endpoint = '/api/v1/signals/notification-test'
  const thresholds = { symbol: 'BTWUSDT_PERP.A', volume: 0.5, oiPercent: 0.1 }
  const status = { state: 'ARMED', thresholds, expiresAt: '2026-12-05T14:00:00Z', matchedWindow: null }
  const fetch = vi.fn(async (path: string, options: RequestInit) => {
    if (path.endsWith('/preview')) return Response.json({ thresholds, evaluated: 276, matches: 34 })
    if (options.method === 'POST') return Response.json(status)
    if (options.method === 'DELETE') return Response.json({ symbols: [thresholds.symbol], test: { ...status, state: 'CANCELLED' } })
    return Response.json({ symbols: [thresholds.symbol], test: null })
  })
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(NotificationTestPanel)
  try {
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain('额外命中 34 个')
    expect(fetch.mock.calls.some(([path, options]) => path === endpoint && options.method === 'POST')).toBe(false)
    await wrapper.findAll('button').find(button => button.text() === '启用测试并等待 Telegram 通知')!.trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(endpoint, expect.objectContaining({ method: 'POST', body: JSON.stringify(thresholds) }))
    expect(wrapper.text()).toContain('等待实时命中')
    await wrapper.findAll('button').find(button => button.text() === '取消测试')!.trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('测试已取消')
  } finally {
    wrapper.unmount()
  }
})
