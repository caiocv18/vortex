import { AxiosError, AxiosHeaders } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { ReactNode } from 'react';
import { AuthProvider, useAuth } from '@/contexts/AuthContext';
import type { User } from '@/types/auth';

const api = vi.hoisted(() => ({
  login: vi.fn(),
  register: vi.fn(),
  refreshToken: vi.fn(),
  logout: vi.fn(),
  forgotPassword: vi.fn(),
  resetPassword: vi.fn(),
  getAuthToken: vi.fn(),
  isTokenExpired: vi.fn(),
  removeAuthToken: vi.fn(),
}));
const toast = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }));

vi.mock('@/services/api', () => ({ apiService: api }));
vi.mock('react-hot-toast', () => ({ default: toast }));
// O formato da URL de volta é testado em authRedirect.test.ts; aqui só importa que o contexto a use
vi.mock('@/utils/authRedirect', () => ({
  getReturnUrl: () => 'http://app.test/home',
  buildAuthRedirectUrl: (returnUrl: string, data: { accessToken: string }) => `${returnUrl}#${data.accessToken}`,
}));

const user: User = {
  id: '1',
  email: 'alice@example.com',
  username: 'alice',
  roles: ['USER'],
  isActive: true,
  isVerified: true,
};

function apiOk<T>(data?: T) {
  return Promise.resolve({ data: { success: true, message: 'ok', timestamp: 'now', data } });
}

function apiError(message?: string) {
  return Promise.reject(message ? { response: { data: { message } } } : new Error('network'));
}

const wrapper = ({ children }: { children: ReactNode }) => <AuthProvider>{children}</AuthProvider>;

async function renderAuth() {
  const hook = renderHook(() => useAuth(), { wrapper });
  // O efeito inicial termina com isLoading false
  await waitFor(() => expect(hook.result.current.isLoading).toBe(false));
  return hook;
}

describe('AuthContext', () => {
  let location: { href: string };

  beforeEach(() => {
    Object.values(api).forEach((fn) => fn.mockReset());
    toast.success.mockReset();
    toast.error.mockReset();
    localStorage.clear();
    location = { href: '' };
    vi.stubGlobal('location', location);
    vi.spyOn(console, 'log').mockImplementation(() => {});
    vi.spyOn(console, 'error').mockImplementation(() => {});
    api.getAuthToken.mockReturnValue(null);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('useAuth outside the provider throws', () => {
    expect(() => renderHook(() => useAuth())).toThrow('useAuth must be used within an AuthProvider');
  });

  describe('initial check', () => {
    it('without a token ends signed out and clears the storage', async () => {
      const { result } = await renderAuth();

      expect(result.current.isAuthenticated).toBe(false);
      expect(api.removeAuthToken).toHaveBeenCalled();
    });

    it('with a valid token refreshes the session', async () => {
      api.getAuthToken.mockReturnValue('access');
      api.isTokenExpired.mockReturnValue(false);
      localStorage.setItem('refreshToken', 'refresh');
      api.refreshToken.mockReturnValue(apiOk({ accessToken: 'novo', user }));

      const { result } = await renderAuth();

      await waitFor(() => expect(result.current.isAuthenticated).toBe(true));
      expect(result.current.user).toEqual(user);
      expect(api.refreshToken).toHaveBeenCalledWith({ refreshToken: 'refresh' });
      expect(localStorage.getItem('accessToken')).toBe('novo');
    });

    it('with a valid token but no refresh token ends signed out', async () => {
      api.getAuthToken.mockReturnValue('access');
      api.isTokenExpired.mockReturnValue(false);

      const { result } = await renderAuth();

      expect(result.current.isAuthenticated).toBe(false);
      expect(api.refreshToken).not.toHaveBeenCalled();
    });

    it('with an expired token ends signed out', async () => {
      api.getAuthToken.mockReturnValue('access');
      api.isTokenExpired.mockReturnValue(true);

      const { result } = await renderAuth();

      expect(result.current.isAuthenticated).toBe(false);
      expect(api.removeAuthToken).toHaveBeenCalled();
    });

    it('a failing check ends signed out', async () => {
      api.getAuthToken.mockImplementation(() => {
        throw new Error('storage blocked');
      });

      const { result } = await renderAuth();

      expect(result.current.isAuthenticated).toBe(false);
      expect(api.removeAuthToken).toHaveBeenCalled();
    });
  });

  describe('refreshToken', () => {
    it('a rejected refresh clears both tokens and returns false', async () => {
      const { result } = await renderAuth();
      localStorage.setItem('accessToken', 'old');
      localStorage.setItem('refreshToken', 'refresh');
      api.refreshToken.mockImplementation(() => apiError());

      let refreshed = true;
      await act(async () => {
        refreshed = await result.current.refreshToken();
      });

      expect(refreshed).toBe(false);
      expect(localStorage.getItem('accessToken')).toBeNull();
      expect(localStorage.getItem('refreshToken')).toBeNull();
    });
  });

  describe.each([
    ['login', 'Login successful!', 'Login failed. Please try again.'],
    ['register', 'Registration successful!', 'Registration failed. Please try again.'],
  ] as const)('%s', (action, success, fallback) => {
    const request = { identifier: 'alice', email: 'alice@example.com', username: 'alice', password: 'x', confirmPassword: 'x' };

    it('stores the tokens and redirects to the main app with them', async () => {
      api[action].mockReturnValue(apiOk({ accessToken: 'acc', refreshToken: 'ref', user }));
      const { result } = await renderAuth();

      await act(() => result.current[action](request as never));

      expect(localStorage.getItem('accessToken')).toBe('acc');
      expect(localStorage.getItem('refreshToken')).toBe('ref');
      expect(result.current.isAuthenticated).toBe(true);
      expect(toast.success).toHaveBeenCalledWith(success);
      expect(location.href).toBe('http://app.test/home#acc');
    });

    it('shows the API message and rethrows on failure', async () => {
      api[action].mockImplementation(() => apiError('Credenciais inválidas'));
      const { result } = await renderAuth();

      await act(() => expect(result.current[action](request as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenCalledWith('Credenciais inválidas');
      expect(result.current.isAuthenticated).toBe(false);
      expect(location.href).toBe('');
    });

    it('falls back to its own message when the API gives none', async () => {
      api[action].mockImplementation(() => apiError());
      const { result } = await renderAuth();

      await act(() => expect(result.current[action](request as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenCalledWith(fallback);
    });
  });

  describe('logout', () => {
    it('revokes the refresh token and signs out', async () => {
      api.logout.mockReturnValue(apiOk());
      localStorage.setItem('accessToken', 'acc');
      localStorage.setItem('refreshToken', 'ref');
      const { result } = await renderAuth();

      await act(() => result.current.logout());

      expect(api.logout).toHaveBeenCalledWith({ refreshToken: 'ref' });
      expect(localStorage.getItem('accessToken')).toBeNull();
      expect(toast.success).toHaveBeenCalledWith('Logged out successfully');
    });

    it('signs out locally even without a refresh token or when the API fails', async () => {
      const { result } = await renderAuth();

      await act(() => result.current.logout());
      expect(api.logout).not.toHaveBeenCalled();

      localStorage.setItem('refreshToken', 'ref');
      api.logout.mockImplementation(() => apiError());
      await act(() => result.current.logout());

      expect(localStorage.getItem('refreshToken')).toBeNull();
      expect(toast.success).toHaveBeenCalledTimes(2);
    });
  });

  describe.each([
    ['forgotPassword', 'Password reset instructions have been sent to your email', 'Failed to send reset email'],
    ['resetPassword', 'Password reset successful! You can now login with your new password.', 'Password reset failed'],
  ] as const)('%s', (action, success, fallback) => {
    it('confirms on success', async () => {
      api[action].mockReturnValue(apiOk());
      const { result } = await renderAuth();

      await act(() => result.current[action]({} as never));

      expect(toast.success).toHaveBeenCalledWith(success);
    });

    it('shows the API message, or its own, and rethrows', async () => {
      const { result } = await renderAuth();

      api[action].mockImplementation(() => apiError('Token expirado'));
      await act(() => expect(result.current[action]({} as never)).rejects.toBeDefined());
      api[action].mockImplementation(() => apiError());
      await act(() => expect(result.current[action]({} as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenNthCalledWith(1, 'Token expirado');
      expect(toast.error).toHaveBeenNthCalledWith(2, fallback);
    });
  });

  // The request body of these calls holds the password or the refresh token, and the axios error carries it in `config`
  it.each([
    ['login', { identifier: 'alice', password: 's3cret' }],
    ['register', { email: 'alice@example.com', username: 'alice', password: 's3cret', confirmPassword: 's3cret' }],
    ['refreshToken', undefined],
    ['logout', undefined],
  ] as const)('a failed %s logs the message and status, never the request', async (action, request) => {
    const { result } = await renderAuth();
    localStorage.setItem('refreshToken', 's3cret');
    api[action].mockImplementation((body: unknown) =>
      Promise.reject(
        new AxiosError('Request failed with status code 401', AxiosError.ERR_BAD_REQUEST, {
          headers: new AxiosHeaders(),
          data: JSON.stringify(body),
        })
      )
    );

    await act(async () => {
      await Promise.resolve(result.current[action](request as never)).catch(() => undefined);
    });

    expect(JSON.stringify(api[action].mock.calls)).toContain('s3cret');
    const printed = JSON.stringify(vi.mocked(console.error).mock.calls);
    expect(printed).toContain('Request failed with status code 401');
    expect(printed).not.toContain('s3cret');
  });

  it('forceReset clears the tokens and signs out', async () => {
    api.login.mockReturnValue(apiOk({ accessToken: 'acc', refreshToken: 'ref', user }));
    const { result } = await renderAuth();
    await act(() => result.current.login({ identifier: 'alice', password: 'x' }));
    api.removeAuthToken.mockClear();

    act(() => result.current.forceReset());

    expect(api.removeAuthToken).toHaveBeenCalled();
    expect(result.current.isAuthenticated).toBe(false);
  });
});
