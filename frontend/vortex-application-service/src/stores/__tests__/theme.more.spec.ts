import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { flushPromises } from '@vue/test-utils'
import { useThemeStore } from '../theme'
import { createMemoryStorage } from '@/__tests__/memoryStorage'

// O Vuetify recusa a troca de tema: a store loga o erro e mantém a preferência gravada
describe('Theme Store when Vuetify rejects the change', () => {
  const failure = new Error('tema inexistente')

  beforeEach(() => {
    setActivePinia(createPinia())
    vi.stubGlobal('localStorage', createMemoryStorage())
    window.vuetify = { theme: { change: vi.fn(() => Promise.reject(failure)) } } as unknown as Window['vuetify']
  })

  afterEach(() => {
    window.vuetify = undefined
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('logs the failure and still records the preference', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    const store = useThemeStore()

    store.toggleTheme()
    await flushPromises()

    expect(store.isDark).toBe(true)
    expect(localStorage.getItem('theme')).toBe('dark')
    expect(error).toHaveBeenCalledWith('[Theme] Falha ao aplicar o tema no Vuetify:', failure)
  })
})
