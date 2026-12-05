import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import SignalHistoryPage from '../src/components/SignalHistoryPage.vue'

afterEach(() => vi.unstubAllGlobals())

it('shows stored evidence, applies history filters and separates the replay summary', async () => {
  const signal = {
    symbol: 'BTCUSDT_PERP.A', outcome: 'MATCH', windowStart: '2026-12-05T07:55:00Z', ruleVersion: 1,
    relativeVolume: '2.5', oiChangeRatio: '0.06', reason: 'COMPLETE',
    evidence: { volume: '25', baselineVolumes: Array<string>(12).fill('10'), previousOiUsd: '100', latestOiUsd: '106' },
  }
  const fetch = vi.fn(async (path: string) => Response.json(path.endsWith('/replay') ? [signal]
    : { items: [{ signal, evaluatedAt: '2026-12-05T08:00:05Z', delivery: { status: 'SENT', attempts: 1, updatedAt: '2026-12-05T08:00:08Z', messageId: 'telegram:42', detail: null } }], total: 1, symbols: [signal.symbol] }))
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(SignalHistoryPage)
  try {
    await flushPromises()
    expect(wrapper.text()).toContain('当期成交量 25')
    expect(wrapper.text()).toContain('Telegram 已接受')
    expect(wrapper.text()).toContain('telegram:42')
    await wrapper.get('select').setValue(signal.symbol)
    await wrapper.findAll('select')[2]?.setValue('168')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(expect.stringContaining('symbol=BTCUSDT_PERP.A&outcome=&hours=168'), expect.any(Object))
    await wrapper.findAll('button').find(button => button.text() === '规则回放')!.trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith('/api/v1/signals/replay', expect.any(Object))
    expect(wrapper.text()).toContain('可判定 1 个窗口 · 命中 1 · 未知 0')
    expect(wrapper.text()).not.toContain('记录于')
    expect(wrapper.text()).not.toContain('telegram:42')
  } finally {
    wrapper.unmount()
  }
})

it('confirms the provider before sending a stored signal and renders the reply as text', async () => {
  const signal = {
    symbol: 'BTC-PERP', outcome: 'MATCH', windowStart: '2026-12-05T07:55:00Z', ruleVersion: 1,
    relativeVolume: '2.5', oiChangeRatio: '0.06', reason: 'COMPLETE',
    evidence: { volume: '25', baselineVolumes: [], previousOiUsd: '100', latestOiUsd: '106' },
  }
  const fetch = vi.fn(async (path: string, _options?: RequestInit) => {
    if (path.endsWith('/signal-analysis')) {
      return Response.json({ model: 'test-model', reply: '<img src=x>放量 2.5 倍', generatedAt: signal.windowStart })
    }
    if (path.endsWith('/integrations')) {
      return Response.json({
        ai: { kind: 'AI', version: 2, enabled: true, secretConfigured: true,
          settings: { model: 'test-model', baseUrl: 'https://model.example/v1' } },
        telegram: { kind: 'TELEGRAM', version: 0, enabled: false, secretConfigured: false, settings: {} },
      })
    }
    return Response.json({ items: [{ signal, evaluatedAt: signal.windowStart, delivery: null }], total: 1, symbols: [signal.symbol] })
  })
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(SignalHistoryPage)
  const button = (label: string) => wrapper.findAll('button').find(item => item.text() === label)!
  try {
    await flushPromises()
    await button('生成 AI 分析').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('https://model.example/v1')
    expect(fetch.mock.calls.some(([path]) => path.endsWith('/signal-analysis'))).toBe(false)
    await button('确认调用').trigger('click')
    await flushPromises()
    const request = fetch.mock.calls.find(([path]) => path.endsWith('/signal-analysis'))
    expect(JSON.parse(String(request?.[1]?.body))).toEqual({
      symbol: signal.symbol, ruleVersion: 1, windowStart: signal.windowStart, confirmed: true, version: 2,
    })
    expect(wrapper.get('.ai-reply').text()).toBe('<img src=x>放量 2.5 倍')
    expect(wrapper.find('.ai-reply img').exists()).toBe(false)
  } finally {
    wrapper.unmount()
  }
})
