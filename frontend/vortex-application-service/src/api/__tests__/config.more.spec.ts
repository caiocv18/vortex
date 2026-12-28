import { inspect } from 'node:util'
import { describe, it, expect, beforeEach, afterEach, vi, type MockInstance } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import axios, {
  AxiosError,
  type AxiosAdapter,
  type AxiosResponse,
  type InternalAxiosRequestConfig,
} from 'axios'
import { apiClient, apiConfig } from '@/api/config'
import { redirectToLoginPage } from '@/api/authService'
import { createMemoryStorage } from '@/__tests__/memoryStorage'
import { refusingAuthService } from '@/__tests__/authServiceFakes'

// O redirecionamento real troca window.location (o jsdom não navega): substitui só essa função
vi.mock('@/api/authService', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/authService')>()
  return { ...actual, redirectToLoginPage: vi.fn() }
})

function response(config: InternalAxiosRequestConfig, status: number): AxiosResponse {
  return { data: { status }, status, statusText: String(status), headers: {}, config, request: {} }
}

describe('API base URL', () => {
  beforeEach(() => {
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllEnvs()
    vi.unstubAllGlobals()
    vi.resetModules()
  })

  async function baseUrlFor(env: { url: string; prod: boolean }, page: string) {
    vi.stubEnv('VITE_API_BASE_URL', env.url)
    vi.stubEnv('PROD', env.prod)
    vi.stubGlobal('location', new URL(page))
    vi.resetModules()
    const config = await import('@/api/config')
    expect(config.apiConfig.basePath).toBe(config.apiClient.defaults.baseURL)
    return config.apiClient.defaults.baseURL
  }

  it('uses VITE_API_BASE_URL when it is set', async () => {
    await expect(
      baseUrlFor({ url: 'http://api.example/api', prod: true }, 'http://vortex.example/'),
    ).resolves.toBe('http://api.example/api')
  })

  // Os paths do cliente gerado começam depois do /api, então toda base termina nele
  it('uses the page origin behind the Docker port 3000', async () => {
    await expect(baseUrlFor({ url: '', prod: false }, 'http://localhost:3000/products')).resolves.toBe(
      'http://localhost:3000/api',
    )
  })

  it('uses the page origin in a production build served from a real host', async () => {
    await expect(baseUrlFor({ url: '', prod: true }, 'https://vortex.example/products')).resolves.toBe(
      'https://vortex.example/api',
    )
  })

  it.each([
    ['a production build on localhost', true],
    ['the development server', false],
  ])('falls back to the local backend for %s', async (_case, prod) => {
    await expect(baseUrlFor({ url: '', prod }, 'http://localhost:5173/')).resolves.toBe(
      'http://localhost:8080/api',
    )
  })

  // O path e a base vêm de lugares diferentes (contrato e config.ts): só a URL inteira prova que os dois se encaixam
  it('calls the route the backend publishes', async () => {
    vi.stubEnv('VITE_API_BASE_URL', '')
    vi.stubEnv('PROD', false)
    vi.stubGlobal('location', new URL('http://localhost:5173/'))
    vi.resetModules()
    const { produtosApi } = await import('@/api')
    const { apiClient: client } = await import('@/api/config')
    const called: string[] = []
    client.defaults.adapter = async (config) => {
      called.push(client.getUri(config))
      return response(config, 204)
    }

    await produtosApi.deleteProduto(7)

    expect(called).toEqual(['http://localhost:8080/api/produtos/7'])
  })
})

describe('apiClient interceptors', () => {
  const originalAdapter = apiClient.defaults.adapter
  let storage: Storage
  let postSpy: MockInstance<typeof axios.post>
  let consoleError: MockInstance<typeof console.error>
  let seen: string[]
  const extraInterceptors: number[] = []

  // Backend que responde `status` e registra o Authorization recebido
  function answerWith(status: number) {
    apiClient.defaults.adapter = vi.fn<AxiosAdapter>(async (config) => {
      seen.push(String(config.headers?.Authorization ?? ''))
      const answer = response(config, status)
      if (status < 300) {
        return answer
      }
      throw new AxiosError('failed', AxiosError.ERR_BAD_RESPONSE, config, {}, answer)
    })
  }

  beforeEach(() => {
    setActivePinia(createPinia())
    storage = createMemoryStorage()
    vi.stubGlobal('localStorage', storage)
    storage.setItem('accessToken', 'access-old')
    storage.setItem('refreshToken', 'refresh-1')
    seen = []

    postSpy = vi.spyOn(axios, 'post')
    vi.mocked(redirectToLoginPage).mockClear()

    consoleError = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    for (const method of ['debug', 'info', 'log', 'warn'] as const) {
      vi.spyOn(console, method).mockImplementation(() => undefined)
    }
  })

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter
    for (const id of extraInterceptors.splice(0)) {
      apiClient.interceptors.request.eject(id)
    }
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('sends no Authorization header when there is no token', async () => {
    storage.removeItem('accessToken')
    answerWith(200)

    await apiClient.get('/produtos')

    expect(seen).toEqual([''])
  })

  it.each([200, 401, 500])('keeps the tokens out of the console on a %i answer', async (status) => {
    answerWith(status)
    postSpy.mockImplementation(refusingAuthService)

    await apiClient.get('/produtos').catch(() => undefined)

    expect(seen).toEqual(['Bearer access-old'])
    const printed = inspect(
      (['debug', 'error', 'info', 'log', 'warn'] as const).map((method) => vi.mocked(console[method]).mock.calls),
      { depth: null },
    )
    expect(printed).toContain('/produtos')
    expect(printed).not.toMatch(/access-old|refresh-1/)
  })

  it('creates the headers when an earlier step removed them', async () => {
    // Interceptor registrado depois roda antes do de config.ts
    extraInterceptors.push(
      apiClient.interceptors.request.use((config) => {
        Reflect.deleteProperty(config, 'headers')
        return config
      }),
    )
    answerWith(200)

    await apiClient.get('/produtos')

    expect(seen).toEqual(['Bearer access-old'])
  })

  it('rejects with the error of an earlier request step', async () => {
    const failure = new Error('bad request config')
    extraInterceptors.push(
      apiClient.interceptors.request.use(() => {
        throw failure
      }),
    )
    answerWith(200)

    await expect(apiClient.get('/produtos')).rejects.toBe(failure)

    expect(seen).toEqual([])
    expect(consoleError).toHaveBeenCalledWith('Request Error:', failure)
  })

  it('passes a server error other than 401 to the caller without touching the session', async () => {
    answerWith(500)

    await expect(apiClient.get('/produtos')).rejects.toMatchObject({ response: { status: 500 } })

    expect(postSpy).not.toHaveBeenCalled()
    expect(storage.getItem('accessToken')).toBe('access-old')
    expect(redirectToLoginPage).not.toHaveBeenCalled()
  })

  it('reports a request that got no response', async () => {
    apiClient.defaults.adapter = vi.fn<AxiosAdapter>(async (config) => {
      throw new AxiosError('Network Error', AxiosError.ERR_NETWORK, config, {})
    })

    await expect(apiClient.get('/produtos')).rejects.toThrow('Network Error')

    expect(consoleError).toHaveBeenCalledWith('❌ [API Error] Network error:', 'Network Error')
    expect(redirectToLoginPage).not.toHaveBeenCalled()
  })

  it('reports a request that could not be sent', async () => {
    apiClient.defaults.adapter = vi.fn<AxiosAdapter>(async (config) => {
      throw new AxiosError('Invalid URL', AxiosError.ERR_INVALID_URL, config)
    })

    await expect(apiClient.get('/produtos')).rejects.toThrow('Invalid URL')

    expect(consoleError).toHaveBeenCalledWith('❌ [API Error] Request setup error:', 'Invalid URL')
    expect(redirectToLoginPage).not.toHaveBeenCalled()
  })
})

describe('apiConfig for the generated clients', () => {
  let storage: Storage

  beforeEach(() => {
    storage = createMemoryStorage()
    vi.stubGlobal('localStorage', storage)
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    vi.resetModules()
  })

  async function currentAccessToken(): Promise<string> {
    const { accessToken } = apiConfig
    if (typeof accessToken !== 'function') {
      throw new TypeError('apiConfig.accessToken must read the token on every call')
    }
    return accessToken()
  }

  it('reads the current token on every call', async () => {
    await expect(currentAccessToken()).resolves.toBe('')

    storage.setItem('accessToken', 'access-new')

    await expect(currentAccessToken()).resolves.toBe('access-new')
    expect(inspect(vi.mocked(console.log).mock.calls)).not.toContain('access-new')
  })

  // O Configuration gerado copia baseOptions no construtor: o getter roda uma vez, ao carregar o módulo
  it.each([
    ['with a token', 'access-1', { Authorization: 'Bearer access-1' }],
    ['without a token', null, {}],
  ])('fixes the base headers %s when the module loads', async (_case, token, expected) => {
    if (token) {
      storage.setItem('accessToken', token)
    }
    vi.resetModules()

    const config = await import('@/api/config')

    expect(config.apiConfig.baseOptions.headers).toEqual(expected)
  })
})
