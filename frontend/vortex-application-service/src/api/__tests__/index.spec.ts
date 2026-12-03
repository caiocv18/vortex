import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import type { AxiosAdapter } from 'axios'
import { tiposProdutoApi } from '@/api'
import { apiClient } from '@/api/config'
import { createMemoryStorage } from '@/__tests__/memoryStorage'

describe('generated API instances', () => {
  const originalAdapter = apiClient.defaults.adapter

  beforeEach(() => {
    const storage = createMemoryStorage()
    storage.setItem('accessToken', 'access-1')
    vi.stubGlobal('localStorage', storage)
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
  })

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('go through the shared apiClient, with its base URL and the bearer token', async () => {
    const adapter = vi.fn<AxiosAdapter>(async (config) => ({
      data: [{ id: 1, nome: 'Eletrônicos' }],
      status: 200,
      statusText: 'OK',
      headers: {},
      config,
      request: {},
    }))
    apiClient.defaults.adapter = adapter

    const result = await tiposProdutoApi.findAllTiposProduto()

    expect(result.data).toEqual([{ id: 1, nome: 'Eletrônicos' }])
    const config = adapter.mock.calls[0]![0]
    expect(config.method).toBe('get')
    expect(config.baseURL).toBe(apiClient.defaults.baseURL)
    expect(config.url).toBe('/tipos-produto')
    expect(config.headers.Authorization).toBe('Bearer access-1')
  })
})
