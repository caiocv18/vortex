import { describe, it, expect, beforeEach, afterEach, vi, type MockInstance } from 'vitest'
import { createLogger } from '@/utils/logger'

type ConsoleMethod = 'debug' | 'info' | 'warn' | 'error'

describe('logger', () => {
  let spies: Record<ConsoleMethod, MockInstance<(...args: unknown[]) => void>>

  beforeEach(() => {
    vi.stubEnv('PROD', false)
    vi.stubEnv('VITE_LOG_LEVEL', '')
    spies = {
      debug: vi.spyOn(console, 'debug').mockImplementation(() => undefined),
      info: vi.spyOn(console, 'info').mockImplementation(() => undefined),
      warn: vi.spyOn(console, 'warn').mockImplementation(() => undefined),
      error: vi.spyOn(console, 'error').mockImplementation(() => undefined),
    }
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllEnvs()
  })

  function logEverything(source = 'Test') {
    const logger = createLogger(source)
    logger.debug('debug message')
    logger.info('info message')
    logger.warn('warn message')
    logger.error('error message')
  }

  function printed(): ConsoleMethod[] {
    return (Object.keys(spies) as ConsoleMethod[]).filter((method) => spies[method].mock.calls.length > 0)
  }

  it.each<[string, ConsoleMethod[]]>([
    ['DEBUG', ['debug', 'info', 'warn', 'error']],
    ['debug', ['debug', 'info', 'warn', 'error']],
    ['INFO', ['info', 'warn', 'error']],
    ['WARN', ['warn', 'error']],
    ['ERROR', ['error']],
    ['NONE', []],
    ['', ['info', 'warn', 'error']],
    ['verbose', ['info', 'warn', 'error']],
  ])('with VITE_LOG_LEVEL=%j prints %j', (level, expected) => {
    vi.stubEnv('VITE_LOG_LEVEL', level)

    logEverything()

    expect(printed()).toEqual(expected)
  })

  it('formats each line with the timestamp, level and source, and passes the data along', () => {
    vi.stubEnv('VITE_LOG_LEVEL', 'DEBUG')
    const data = { id: 7 }

    createLogger('Products').debug('loaded', data)

    expect(spies.debug).toHaveBeenCalledExactlyOnceWith(
      expect.stringMatching(/^\[\d{4}-\d{2}-\d{2}T[\d:.]+Z\] DEBUG \[Products\] loaded$/),
      data,
    )
  })

  // Só o nível do logger: no bundle publicado nem o console.error sobra (dropConsole do vite.config.ts)
  it('in production lets only errors through, whatever VITE_LOG_LEVEL says', () => {
    vi.stubEnv('PROD', true)
    vi.stubEnv('VITE_LOG_LEVEL', 'DEBUG')

    logEverything('Prod')

    expect(printed()).toEqual(['error'])
  })

  it('logs API calls with and without the status code', () => {
    vi.stubEnv('VITE_LOG_LEVEL', 'DEBUG')
    const logger = createLogger('Api')

    logger.apiCall('GET', '/api/produtos', 200)
    logger.apiCall('POST', '/api/auth/logout')

    expect(spies.debug.mock.calls.map(([message]) => String(message).split('] ').pop())).toEqual([
      'API GET /api/produtos - 200',
      'API POST /api/auth/logout',
    ])
  })

  it('logs user actions with their details', () => {
    const details = { page: 'login' }

    createLogger('Auth').userAction('Redirecting', details)

    expect(spies.info).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining('[Auth] User action: Redirecting'),
      details,
    )
  })

  it('warns about operations slower than one second and logs the others as debug', () => {
    vi.stubEnv('VITE_LOG_LEVEL', 'DEBUG')
    const logger = createLogger('Perf')

    logger.performance('load products', 1001)
    logger.performance('load types', 1000)

    expect(spies.warn).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining('Slow operation: load products took 1001ms'),
      undefined,
    )
    expect(spies.debug).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining('Performance: load types took 1000ms'),
      undefined,
    )
  })

  it('logs uncaught errors and unhandled promise rejections of the page', () => {
    const error = new Error('boom')
    window.dispatchEvent(
      new ErrorEvent('error', { message: 'boom', filename: 'app.js', lineno: 10, colno: 4, error }),
    )
    const rejection = new Event('unhandledrejection')
    Object.defineProperty(rejection, 'reason', { value: 'network down' })
    window.dispatchEvent(rejection)

    expect(spies.error).toHaveBeenCalledWith(expect.stringContaining('[Global] Uncaught error'), {
      message: 'boom',
      filename: 'app.js',
      lineno: 10,
      colno: 4,
      error,
    })
    expect(spies.error).toHaveBeenCalledWith(
      expect.stringContaining('[Global] Unhandled promise rejection'),
      { reason: 'network down' },
    )
  })
})
