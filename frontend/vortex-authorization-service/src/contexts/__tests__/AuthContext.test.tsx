import { AxiosError, AxiosHeaders } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import type { ReactNode } from 'react';
import { AuthProvider, useAuth } from '@/contexts/AuthContext';
import type { User } from '@/types/auth';

const api = vi.hoisted(() => ({
  login: vi.fn(),
  register: vi.fn(),
  forgotPassword: vi.fn(),
  resetPassword: vi.fn(),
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

const renderAuth = () => renderHook(() => useAuth(), { wrapper });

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
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('useAuth outside the provider throws', () => {
    expect(() => renderHook(() => useAuth())).toThrow('useAuth must be used within an AuthProvider');
  });

  describe('startup', () => {
    it('clears the tokens an older version stored, without reading them', () => {
      localStorage.setItem('accessToken', 'old-access');
      localStorage.setItem('refreshToken', 'old-refresh');
      localStorage.setItem('theme', 'dark');
      const getItem = vi.spyOn(Storage.prototype, 'getItem');

      const { result } = renderAuth();

      // Before the reads of the test itself. A renewal has to read a token first, whatever it calls next
      expect(getItem).not.toHaveBeenCalledWith('accessToken');
      expect(getItem).not.toHaveBeenCalledWith('refreshToken');
      expect(localStorage.getItem('accessToken')).toBeNull();
      expect(localStorage.getItem('refreshToken')).toBeNull();
      expect(localStorage.getItem('theme')).toBe('dark');
      expect(result.current.isAuthenticated).toBe(false);
    });

    it('still signs in when the browser blocks the storage', async () => {
      const blocked = () => {
        throw new DOMException('The operation is insecure.', 'SecurityError');
      };
      vi.stubGlobal('localStorage', { getItem: blocked, setItem: blocked, removeItem: blocked });
      api.login.mockReturnValue(apiOk({ accessToken: 'acc', refreshToken: 'ref', user }));

      const { result } = renderAuth();
      await act(() => result.current.login({ identifier: 'alice', password: 'x' }));

      expect(location.href).toBe('http://app.test/home#acc');
    });
  });

  describe.each([
    ['login', 'Login successful!', 'Login failed. Please try again.'],
    ['register', 'Registration successful!', 'Registration failed. Please try again.'],
  ] as const)('%s', (action, success, fallback) => {
    const request = { identifier: 'alice', email: 'alice@example.com', username: 'alice', password: 'x', confirmPassword: 'x' };

    it('redirects to the main app with the tokens and leaves nothing in the browser storage', async () => {
      api[action].mockReturnValue(apiOk({ accessToken: 'acc', refreshToken: 'ref', user }));
      const { result } = renderAuth();

      await act(() => result.current[action](request as never));

      expect(localStorage).toHaveLength(0);
      expect(sessionStorage).toHaveLength(0);
      expect(result.current.isAuthenticated).toBe(true);
      expect(toast.success).toHaveBeenCalledWith(success);
      expect(location.href).toBe('http://app.test/home#acc');
    });

    it('shows the API message and rethrows on failure', async () => {
      api[action].mockImplementation(() => apiError('Credenciais inválidas'));
      const { result } = renderAuth();

      await act(() => expect(result.current[action](request as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenCalledWith('Credenciais inválidas');
      expect(result.current.isAuthenticated).toBe(false);
      expect(location.href).toBe('');
    });

    it('falls back to its own message when the API gives none', async () => {
      api[action].mockImplementation(() => apiError());
      const { result } = renderAuth();

      await act(() => expect(result.current[action](request as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenCalledWith(fallback);
    });
  });

  describe.each([
    ['forgotPassword', 'Password reset instructions have been sent to your email', 'Failed to send reset email'],
    ['resetPassword', 'Password reset successful! You can now login with your new password.', 'Password reset failed'],
  ] as const)('%s', (action, success, fallback) => {
    it('confirms on success', async () => {
      api[action].mockReturnValue(apiOk());
      const { result } = renderAuth();

      await act(() => result.current[action]({} as never));

      expect(toast.success).toHaveBeenCalledWith(success);
    });

    it('shows the API message, or its own, and rethrows', async () => {
      const { result } = renderAuth();

      api[action].mockImplementation(() => apiError('Token expirado'));
      await act(() => expect(result.current[action]({} as never)).rejects.toBeDefined());
      api[action].mockImplementation(() => apiError());
      await act(() => expect(result.current[action]({} as never)).rejects.toBeDefined());

      expect(toast.error).toHaveBeenNthCalledWith(1, 'Token expirado');
      expect(toast.error).toHaveBeenNthCalledWith(2, fallback);
    });
  });

  // The request body of these calls holds the password, and the axios error carries it in `config`
  it.each([
    ['login', { identifier: 'alice', password: 's3cret' }],
    ['register', { email: 'alice@example.com', username: 'alice', password: 's3cret', confirmPassword: 's3cret' }],
  ] as const)('a failed %s logs the message and status, never the request', async (action, request) => {
    const { result } = renderAuth();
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

  it('forceReset signs out', async () => {
    api.login.mockReturnValue(apiOk({ accessToken: 'acc', refreshToken: 'ref', user }));
    const { result } = renderAuth();
    await act(() => result.current.login({ identifier: 'alice', password: 'x' }));
    expect(result.current.isAuthenticated).toBe(true);

    act(() => result.current.forceReset());

    expect(result.current.isAuthenticated).toBe(false);
  });
});
