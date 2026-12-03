// @vitest-environment node
// Sem window (SSR, worker de build): o logger funciona e não registra os handlers globais da página
import { describe, it, expect, afterEach, vi } from 'vitest'
import { createLogger } from '@/utils/logger'

describe('logger outside the browser', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('loads without a window and still logs', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => undefined)

    createLogger('Server').error('failed')

    expect(typeof globalThis.window).toBe('undefined')
    expect(error).toHaveBeenCalledExactlyOnceWith(expect.stringContaining('[Server] failed'), undefined)
  })
})
