import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import SettingsPage from '../src/components/SettingsPage.vue'
let wrapper: VueWrapper | undefined
function route(key: string) {
  window.history.replaceState(null, '', `/#/settings/${key}`)
  window.dispatchEvent(new HashChangeEvent('hashchange'))
}
afterEach(() => { wrapper?.unmount(); wrapper = undefined; window.history.replaceState(null, '', '/'); localStorage.clear(); vi.unstubAllGlobals(); vi.restoreAllMocks() })
describe('settings page', () => {
  it('routes integration settings to server-backed panels', async () => {
    route('telegram'); wrapper = mount(SettingsPage, { global: { stubs: { IntegrationSettings: true } } })
    expect(wrapper.findComponent({ name: 'IntegrationSettings' }).props('kind')).toBe('telegram')
    route('ai'); await flushPromises()
    expect(wrapper.findComponent({ name: 'IntegrationSettings' }).props('kind')).toBe('ai')
    expect(wrapper.find('form').exists()).toBe(false)
  })
  it.each(['', 'display', 'system'])('defaults to Telegram for the settings path %s', key => {
    route(key); wrapper = mount(SettingsPage, { global: { stubs: { IntegrationSettings: true } } })
    expect(wrapper.findComponent({ name: 'IntegrationSettings' }).props('kind')).toBe('telegram')
    expect(wrapper.get('nav [aria-current="page"]').attributes('href')).toBe('#/settings/telegram')
    expect(wrapper.find('a[href="#/settings/display"]').exists()).toBe(false)
    expect(wrapper.find('a[href="#/settings/system"]').exists()).toBe(false)
  })
})
