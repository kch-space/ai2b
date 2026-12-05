import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import Dashboard from '../src/components/Dashboard.vue'
import MarketProviders from '../src/components/MarketProviders.vue'
import { defaults, savePreferences } from '../src/settings/preferences'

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

  it('uses the saved overview refresh interval', async () => {
    vi.useFakeTimers()
    savePreferences({ ...defaults(), refreshSeconds: 15 })
    const fetch = mockFeeds([])
    wrappers.push(mount(Dashboard))
    await flushPromises()
    await vi.advanceTimersByTimeAsync(14999)
    expect(fetch).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(fetch).toHaveBeenCalledTimes(2)
  })
})
