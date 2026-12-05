import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, expect, it, vi } from 'vitest'
import PanelAccess from '../src/components/PanelAccess.vue'

afterEach(() => vi.unstubAllGlobals())

it('keeps the panel hidden until login and sends CSRF tokens with login and logout', async () => {
  let authenticated = false
  const fetch = vi.fn(async (path: string, options?: RequestInit) => {
    if (path.endsWith('/csrf')) return Response.json({ token: authenticated ? 'signed-in-token' : 'pre-login-token', configured: true })
    if (path.endsWith('/session')) return new Response(null, { status: authenticated ? 204 : 401 })
    if (path.endsWith('/login')) {
      expect(options?.headers).toEqual({ 'X-CSRF-TOKEN': 'pre-login-token' })
      expect((options?.body as URLSearchParams).get('username')).toBe('admin')
      authenticated = true
    }
    if (path.endsWith('/logout')) {
      expect(options?.headers).toEqual({ 'X-CSRF-TOKEN': 'signed-in-token' })
      authenticated = false
    }
    return new Response(null, { status: 204 })
  })
  vi.stubGlobal('fetch', fetch)
  const wrapper = mount(PanelAccess, { global: { stubs: {
    App: { template: '<div data-testid="protected-panel"><slot name="session" /></div>' },
  } } })
  try {
    await flushPromises()
    expect(wrapper.find('[data-testid="protected-panel"]').exists()).toBe(false)
    await wrapper.get('#panel-username').setValue('admin')
    await wrapper.get('#panel-password').setValue('test-password')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.find('[data-testid="protected-panel"]').exists()).toBe(true)
    await wrapper.get('button').trigger('click')
    await flushPromises()
    expect(wrapper.find('form').exists()).toBe(true)
    expect(wrapper.find('[data-testid="protected-panel"]').exists()).toBe(false)
  } finally {
    wrapper.unmount()
  }
})
