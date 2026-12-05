import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import Dashboard from '../src/components/Dashboard.vue'
import MarketProviders from '../src/components/MarketProviders.vue'

const wrappers: ReturnType<typeof mount>[] = []
const collectedAt = '2026-12-05T03:00:00Z'
const signal = { symbol: 'BTCUSDT_PERP.A', outcome: 'MATCH', windowStart: collectedAt, relativeVolume: '2.5', oiChangeRatio: '0.06' }

function feed(id: string, provider: string, status: string, snapshot: object | null = null) {
  return { id, provider, attempt: { status, error: null, retryAt: null }, snapshot }
}

function mockFeeds(feeds: ReturnType<typeof feed>[]) {
  const fetch = vi.fn(async () => new Response(JSON.stringify({ feeds, symbols: [signal.symbol], signals: [signal] })))
  vi.stubGlobal('fetch', fetch)
  return fetch
}

afterEach(() => {
  wrappers.splice(0).forEach(wrapper => wrapper.unmount())
  localStorage.clear()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('third-party dashboard', () => {
  it('renders spot prices and the Coinalyze signal from the summary feed', async () => {
    const fetch = mockFeeds([
      feed('coins', 'CoinGecko', 'OK', { collectedAt, data: [{ id: 'bitcoin', symbol: 'btc', current_price: '90001' }] }),
      feed('ohlcv-history', 'Coinalyze', 'OK'),
    ])
    const wrapper = mount(Dashboard)
    wrappers.push(wrapper)
    await flushPromises()
    expect(wrapper.get('h1').text()).toBe('市场概览')
    expect(wrapper.text()).toContain('90001')
    expect(wrapper.text()).toContain('BTCUSDT_PERP.A')
    expect(wrapper.text()).toContain('2.50')
    expect(wrapper.text()).not.toContain('全市场合约')
    expect(fetch).toHaveBeenCalledExactlyOnceWith('/api/v1/market-providers?summary=true', expect.any(Object))
  })

  it('shows missing providers once and keeps the diagnostic credential instructions separate', async () => {
    const fetch = mockFeeds([
      feed('coins', 'CoinGecko', 'NOT_CONFIGURED'),
      feed('ohlcv-history', 'Coinalyze', 'NOT_CONFIGURED'),
      feed('funding-rate-history', 'Coinalyze', 'NOT_CONFIGURED'),
    ])
    const dashboard = mount(Dashboard)
    const diagnostics = mount(MarketProviders)
    wrappers.push(dashboard, diagnostics)
    await flushPromises()
    expect(dashboard.find('a[href="#/providers"]').exists()).toBe(true)
    expect(dashboard.text().match(/Coinalyze/g)).toHaveLength(1)
    expect(dashboard.text()).not.toContain('等待连续样本')
    expect(diagnostics.text().match(/COINALYZE_API_KEY/g)).toHaveLength(1)
    expect(diagnostics.text()).not.toContain('下次允许请求')
    expect(fetch).toHaveBeenCalledWith('/api/v1/market-providers', expect.any(Object))
  })

  it('distinguishes a stored coverage snapshot from a feed waiting for its first collection', async () => {
    mockFeeds([
      feed('future-markets', 'Coinalyze', 'WAITING', { collectedAt, data: [] }),
      feed('ohlcv-history', 'Coinalyze', 'WAITING'),
    ])
    const wrapper = mount(MarketProviders)
    wrappers.push(wrapper)
    await flushPromises()
    const [coverage, history] = wrapper.findAll('tbody tr')
    expect(coverage?.text()).toContain('已有快照 · 等待更新')
    expect(history?.text()).toContain('等待采集')
  })

  it('updates sampling as soon as the scan list is saved, even when the snapshot still contains old markets', async () => {
    const oldSymbol = 'ETHUSDT_PERP.A'
    const nextSymbol = 'BTWUSDT_PERP.A'
    const entries = [signal.symbol, oldSymbol, nextSymbol].map(symbol => ({
      symbol, enabled: true, market: null, lastCompleteWindow: null,
    }))
    const fetch = vi.fn(async (url: string, options: RequestInit) => {
      if (url.endsWith('/scan')) {
        if (options.method === 'PUT') return Response.json({ version: 2, limit: 16,
          entries: entries.map(entry => ({ ...entry, enabled: entry.symbol !== oldSymbol })) })
        return Response.json({ version: 1, limit: 16, entries })
      }
      return Response.json({
        symbols: entries.map(entry => entry.symbol),
        signals: [signal],
        feeds: [feed('ohlcv-history', 'Coinalyze', 'OK', { collectedAt,
          data: [signal.symbol, oldSymbol].map(symbol => ({ symbol, missingPoints: 288, history: [] })) })],
      })
    })
    vi.stubGlobal('fetch', fetch)
    const wrapper = mount(MarketProviders)
    wrappers.push(wrapper)
    await flushPromises()
    const samples = wrapper.findAll('section').find(section => section.find('h2').text() === '永续合约采样')!
    expect(samples.text()).toContain(`${oldSymbol} · 0/288`)
    expect(samples.text()).toContain(`${nextSymbol} · 暂无该指标样本`)
    await wrapper.get(`input[aria-label="启用 ${oldSymbol}"]`).setValue(false)
    await wrapper.findAll('button').find(button => button.text() === '保存扫描范围')!.trigger('click')
    await flushPromises()
    expect(samples.text()).not.toContain(oldSymbol)
    expect(samples.text()).toContain('扫描标的（2 个合约）')
    expect(samples.text()).toContain(`${nextSymbol} · 暂无该指标样本`)
  })

  it('refreshes the overview every 30 seconds', async () => {
    vi.useFakeTimers()
    const fetch = mockFeeds([])
    wrappers.push(mount(Dashboard))
    await flushPromises()
    await vi.advanceTimersByTimeAsync(29999)
    expect(fetch).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(fetch).toHaveBeenCalledTimes(2)
  })
})
