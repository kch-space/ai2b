import { describe, expect, it } from 'vitest'
import { validateAI, validateBaseUrl, validateTelegram } from '../src/settings/integrationValidation'

const model = { baseUrl: 'https://api.openai.com/v1', model: 'research-model', temperature: '0.2', maxTokens: '1024' }

describe('integration configuration validation', () => {
  it('blocks URL credentials/query strings and unsafe remote HTTP', () => {
    for (const url of ['https://user:secret@example.com/v1', 'https://example.com/v1?key=secret', 'https://example.com/v1#secret', 'http://example.com/v1', 'file:///tmp/model', 'invalid']) {
      expect(validateBaseUrl(url)).not.toBeNull()

    }
    expect(validateBaseUrl('http://localhost:11434/v1')).toBeNull()
    expect(validateBaseUrl('https://example.com/v1')).toBeNull()
  })
  it('allows Token-only setup but requires Chat ID before enabling', () => {
    const token = '123456789:abcdefghijklmnopqrstuvw'
    expect(validateTelegram(token, '', false)).toEqual([])
    expect(validateTelegram(token, '', true)).toHaveLength(1)
    expect(validateTelegram(token, 'phone', false)).toHaveLength(1)
    expect(validateTelegram('', '', false)).toHaveLength(1)
  })
  it('checks syntax without claiming credentials are valid', () => {
    expect(validateTelegram('123456789:abcdefghijklmnopqrstuvw', '-1001234567890')).toEqual([])
    expect(validateTelegram('', 'phone')).toHaveLength(2)
    expect(validateAI(model, 'test-only-key')).toEqual([])
    expect(validateAI({ ...model, model: '', temperature: 'NaN', maxTokens: '-1' }, '')).toHaveLength(4)
  })
})
