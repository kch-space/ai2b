import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import ScanRange from '../src/components/ScanRange.vue'

afterEach(() => vi.unstubAllGlobals())

it('searches the directory and saves the updated watchlist together', async () => {
  const btc = { symbol: 'BTCUSDT_PERP.A', enabled: true, market: null, lastCompleteWindow: null }
  const btw = { symbol: 'BTWUSDT_PERP.A', exchange: 'A', asset: 'BTW', quote: 'USDT' }
  const path = '/api/v1/market-providers/scan'
  const fetch = vi.fn(async (url: string, options: RequestInit) => {
    if (url.includes('/markets?')) return Response.json([btw])
    if (options.method === 'PUT') return Response.json({ version: 6, limit: 16, entries: [
      { ...btc, enabled: false }, { symbol: btw.symbol, enabled: true, market: btw, lastCompleteWindow: null },
    ] })
    return Response.json({ version: 5, limit: 16, entries: [btc] })
  })
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(ScanRange, { props: { signals: [] } })
  try {
    await flushPromises()
    await wrapper.get('input[aria-label="启用 BTCUSDT_PERP.A"]').setValue(false)
    await wrapper.get('#scan-query').setValue('BTW')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    await wrapper.get('button[aria-label="添加 BTWUSDT_PERP.A"]').trigger('click')
    const save = wrapper.findAll('button').find(button => button.text() === '保存扫描范围')!
    await save.trigger('click')
    await flushPromises()
    const update = fetch.mock.calls.find(([url, options]) => url === path && options.method === 'PUT')
    expect(JSON.parse(String(update?.[1].body))).toEqual({ version: 5, entries: [
      { symbol: btc.symbol, enabled: false }, { symbol: btw.symbol, enabled: true },
    ] })
    expect(wrapper.text()).toContain('扫描名单已保存，从下一轮采集生效。')
    expect(wrapper.text()).toContain('已停用')
  } finally {
    wrapper.unmount()
  }
})
