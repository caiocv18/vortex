import { inspect } from 'node:util'
import { describe, it, expect, beforeEach, afterEach, vi, type MockInstance } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { flushPromises } from '@vue/test-utils'
import axios from 'axios'
import { useAuthStore } from '@/stores/auth'
import { AUTH_LOGOUT_URL, AUTH_REFRESH_URL, redirectToAuthPage } from '@/api/authService'
import { createMemoryStorage } from '@/__tests__/memoryStorage'
import { failingAuthService, refreshResponse, refusingAuthService } from '@/__tests__/authServiceFakes'

// O redirecionamento real troca window.location (o jsdom não navega): substitui só essa função
vi.mock('@/api/authService', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/api/authService')>()
  return { ...actual, redirectToAuthPage: vi.fn() }
})

// JWT com só o que a store lê: o exp (em segundos) do payload
function jwt(expiresInSeconds: number): string {
  const exp = Math.floor(Date.now() / 1000) + expiresInSeconds
  return `header.${btoa(JSON.stringify({ exp }))}.signature`
}

const STORED_USER = { id: '1', email: 'ana@vortex.dev', username: 'ana', roles: ['USER'] }

describe('auth store session checks', () => {
  let storage: Storage
  let postSpy: MockInstance<typeof axios.post>
  let consoleError: MockInstance<typeof console.error>
  let consoleInfo: MockInstance<typeof console.info>

  beforeEach(() => {
    // O logger da store lê o nível na criação: DEBUG para todo log chegar ao console espionado
    vi.stubEnv('PROD', false)
    vi.stubEnv('VITE_LOG_LEVEL', 'DEBUG')
    setActivePinia(createPinia())
    storage = createMemoryStorage()
    vi.stubGlobal('localStorage', storage)
    storage.setItem('accessToken', jwt(3600))
    storage.setItem('refreshToken', 'refresh-1')
    storage.setItem('vortex_user', JSON.stringify(STORED_USER))

    postSpy = vi.spyOn(axios, 'post')
    vi.mocked(redirectToAuthPage).mockClear()

    vi.spyOn(console, 'log').mockImplementation(() => undefined)
    vi.spyOn(console, 'debug').mockImplementation(() => undefined)
    vi.spyOn(console, 'warn').mockImplementation(() => undefined)
    consoleInfo = vi.spyOn(console, 'info').mockImplementation(() => undefined)
    consoleError = vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
    vi.unstubAllEnvs()
  })

  it('ignores a stored user it cannot parse', () => {
    storage.setItem('vortex_user', '{broken')

    const store = useAuthStore()

    expect(store.user).toBeNull()
    expect(store.isAuthenticated).toBe(false)
    expect(consoleError).toHaveBeenCalledWith(
      expect.stringContaining('Error parsing stored user data'),
      expect.any(SyntaxError),
    )
  })

  it('tells an expired token from a valid one, and treats a malformed token as expired', () => {
    const store = useAuthStore()

    expect(store.isTokenExpired(jwt(-60))).toBe(true)
    expect(store.isTokenExpired(jwt(3600))).toBe(false)
    expect(store.isTokenExpired('not-a-jwt')).toBe(true)
  })

  describe('checkAuth', () => {
    it('is false without a token, without calling the auth service', async () => {
      storage.removeItem('accessToken')
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(false)
      expect(postSpy).not.toHaveBeenCalled()
    })

    it('is true for a valid token and a known user', async () => {
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(true)
      expect(postSpy).not.toHaveBeenCalled()
    })

    it('is false for a valid token without a user', async () => {
      storage.removeItem('vortex_user')
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(false)
      expect(postSpy).not.toHaveBeenCalled()
    })

    it('renews an expired token and stays signed in', async () => {
      storage.setItem('accessToken', jwt(-60))
      postSpy.mockResolvedValue(refreshResponse('access-new', 'refresh-2'))
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(true)

      expect(postSpy).toHaveBeenCalledExactlyOnceWith(
        AUTH_REFRESH_URL,
        { refreshToken: 'refresh-1' },
        expect.objectContaining({ signal: expect.any(AbortSignal) }),
      )
      expect(store.token).toBe('access-new')
      expect(storage.getItem('accessToken')).toBe('access-new')
      expect(redirectToAuthPage).not.toHaveBeenCalled()
    })

    it('logs out and answers false when the expired token cannot be renewed', async () => {
      storage.setItem('accessToken', jwt(-60))
      postSpy.mockImplementation(refusingAuthService)
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(false)
      await flushPromises()

      // O refresh com falha já apagou o refresh token: o logout não chama o serviço de novo
      expect(postSpy).toHaveBeenCalledTimes(1)
      expect(store.token).toBeNull()
      expect(store.user).toBeNull()
      expect(storage.getItem('accessToken')).toBeNull()
      expect(redirectToAuthPage).toHaveBeenCalledExactlyOnceWith('login')
    })

    it('keeps the session when the auth service fails to renew the expired token', async () => {
      const expired = jwt(-60)
      storage.setItem('accessToken', expired)
      postSpy.mockImplementation(failingAuthService)
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(true)
      await flushPromises()

      // Só o refresh, sem o logout que revogaria a sessão no serviço
      expect(postSpy).toHaveBeenCalledTimes(1)
      expect(storage.getItem('accessToken')).toBe(expired)
      expect(storage.getItem('refreshToken')).toBe('refresh-1')
      expect(storage.getItem('vortex_user')).toBe(JSON.stringify(STORED_USER))
      expect(store.isAuthenticated).toBe(true)
      expect(redirectToAuthPage).not.toHaveBeenCalled()
    })

    it('answers false when the token cannot be read at all', async () => {
      storage.setItem('accessToken', 'not-a-jwt')
      const store = useAuthStore()

      await expect(store.checkAuth()).resolves.toBe(false)

      expect(postSpy).not.toHaveBeenCalled()
      expect(consoleError).toHaveBeenCalledWith(
        expect.stringContaining('Authentication validation failed'),
        expect.anything(),
      )
    })
  })

  describe('initializeAuth', () => {
    it.each(['accessToken', 'refreshToken', 'vortex_user'])(
      'is false when %s is missing from the storage',
      async (missing) => {
        const store = useAuthStore()
        storage.removeItem(missing)

        await expect(store.initializeAuth()).resolves.toBe(false)
        expect(postSpy).not.toHaveBeenCalled()
      },
    )

    it('loads a complete, valid session from the storage', async () => {
      const token = jwt(3600)
      const store = useAuthStore()
      store.token = null
      store.user = null
      storage.setItem('accessToken', token)

      await expect(store.initializeAuth()).resolves.toBe(true)

      expect(store.token).toBe(token)
      expect(store.refreshToken).toBe('refresh-1')
      expect(store.user).toEqual(STORED_USER)
      expect(store.isAuthenticated).toBe(true)
    })

    it('drops the session when the stored token can no longer be renewed', async () => {
      storage.setItem('accessToken', jwt(-60))
      postSpy.mockImplementation(refusingAuthService)
      const store = useAuthStore()

      await expect(store.initializeAuth()).resolves.toBe(false)
      await flushPromises()

      expect(store.token).toBeNull()
      expect(store.refreshToken).toBeNull()
      expect(store.user).toBeNull()
      expect(store.isAuthenticated).toBe(false)
    })

    // checkAuth responde false sem limpar nada quando não lê o token: quem derruba a sessão é o initializeAuth
    it('drops the session it loaded when the stored token cannot be read', async () => {
      storage.setItem('accessToken', 'not-a-jwt')
      const store = useAuthStore()

      await expect(store.initializeAuth()).resolves.toBe(false)

      expect(postSpy).not.toHaveBeenCalled()
      expect(redirectToAuthPage).not.toHaveBeenCalled()
      expect(store.token).toBeNull()
      expect(store.refreshToken).toBeNull()
      expect(store.user).toBeNull()
    })

    it('is false when the stored user cannot be parsed', async () => {
      const store = useAuthStore()
      storage.setItem('vortex_user', '{broken')

      await expect(store.initializeAuth()).resolves.toBe(false)

      expect(postSpy).not.toHaveBeenCalled()
      expect(consoleError).toHaveBeenCalledWith(
        expect.stringContaining('Authentication initialization failed'),
        expect.any(SyntaxError),
      )
    })
  })

  it('keeps the current refresh token and user when the refresh response omits them', async () => {
    postSpy.mockResolvedValue({ data: { success: true, data: { accessToken: 'access-new' } } })
    const store = useAuthStore()

    await expect(store.attemptTokenRefresh()).resolves.toBe('renewed')

    expect(store.token).toBe('access-new')
    expect(store.refreshToken).toBe('refresh-1')
    expect(storage.getItem('refreshToken')).toBe('refresh-1')
    expect(store.user).toEqual(STORED_USER)
    expect(storage.getItem('vortex_user')).toBe(JSON.stringify(STORED_USER))
  })

  it.each(['attemptTokenRefresh', 'logout'] as const)(
    'logs why a refused %s failed, never the refresh token it sent',
    async (action) => {
      postSpy.mockImplementation(refusingAuthService)
      const store = useAuthStore()

      await store[action]()

      expect(postSpy.mock.calls.map(([, body]) => body)).toEqual([{ refreshToken: 'refresh-1' }])
      const printed = inspect(
        (['debug', 'error', 'info', 'log', 'warn'] as const).map((method) => vi.mocked(console[method]).mock.calls),
        { depth: null },
      )
      expect(printed).toContain('Request failed with status code 401')
      expect(printed).not.toContain('refresh-1')
    },
  )

  describe('logout', () => {
    it('revokes the refresh token on the server, then clears the session and goes to login', async () => {
      postSpy.mockResolvedValue({ data: { success: true } })
      const store = useAuthStore()

      await store.logout()

      expect(postSpy).toHaveBeenCalledExactlyOnceWith(
        AUTH_LOGOUT_URL,
        { refreshToken: 'refresh-1' },
        expect.objectContaining({ signal: expect.any(AbortSignal) }),
      )
      expect(consoleInfo).toHaveBeenCalledWith(
        expect.stringContaining('Server logout successful'),
        undefined,
      )
      expect(storage.getItem('accessToken')).toBeNull()
      expect(store.isAuthenticated).toBe(false)
      expect(redirectToAuthPage).toHaveBeenCalledExactlyOnceWith('login')
    })

    it('skips the server call when there is no refresh token', async () => {
      storage.removeItem('refreshToken')
      const store = useAuthStore()

      await store.logout()

      expect(postSpy).not.toHaveBeenCalled()
      expect(storage.getItem('accessToken')).toBeNull()
      expect(storage.getItem('vortex_user')).toBeNull()
      expect(store.user).toBeNull()
      expect(redirectToAuthPage).toHaveBeenCalledExactlyOnceWith('login')
    })
  })
})
