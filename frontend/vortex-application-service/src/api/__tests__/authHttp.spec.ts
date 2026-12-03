import { describe, it, expect, beforeEach, afterEach, vi, type MockInstance } from 'vitest'
import axios from 'axios'
import { requestSessionRefresh } from '@/api/authHttp'
import { AUTH_REFRESH_URL } from '@/api/authService'
import { refreshResponse } from '@/__tests__/authServiceFakes'

describe('requestSessionRefresh', () => {
  let postSpy: MockInstance<typeof axios.post>

  beforeEach(() => {
    postSpy = vi.spyOn(axios, 'post')
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('returns the session the auth service issued', async () => {
    postSpy.mockResolvedValue(refreshResponse('access-new', 'refresh-2'))

    const session = await requestSessionRefresh('refresh-1')

    expect(session.accessToken).toBe('access-new')
    expect(session.refreshToken).toBe('refresh-2')
    expect(postSpy).toHaveBeenCalledExactlyOnceWith(
      AUTH_REFRESH_URL,
      { refreshToken: 'refresh-1' },
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    )
  })

  it('rejects with the service message when the service refuses the refresh', async () => {
    postSpy.mockResolvedValue({
      data: { success: false, message: 'Refresh token revoked', data: { accessToken: 'access-new' } },
    })

    await expect(requestSessionRefresh('refresh-1')).rejects.toThrow('Refresh token revoked')
  })

  it('rejects a session without an access token', async () => {
    postSpy.mockResolvedValue({ data: { success: true, data: { refreshToken: 'refresh-2' } } })

    await expect(requestSessionRefresh('refresh-1')).rejects.toThrow('Invalid refresh response')
  })

  it('rejects an empty response', async () => {
    postSpy.mockResolvedValue({ data: undefined })

    await expect(requestSessionRefresh('refresh-1')).rejects.toThrow('Invalid refresh response')
  })
})
