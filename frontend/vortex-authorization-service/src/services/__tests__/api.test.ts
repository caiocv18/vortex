import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AxiosError, AxiosHeaders } from 'axios';
import type { AxiosAdapter, AxiosInstance, AxiosResponse, CreateAxiosDefaults, InternalAxiosRequestConfig } from 'axios';

// O axios de verdade roda (interceptors, merge de config, headers); só a rede é trocada por um adapter
// falso. O create é embrulhado para guardar a config e a instância que o ApiService cria ao ser importado
const net = vi.hoisted(() => ({
  adapter: vi.fn(),
  createConfig: undefined as unknown,
  instance: undefined as unknown,
}));

vi.mock('axios', async (importOriginal) => {
  const actual = await importOriginal<typeof import('axios')>();
  const create = (config?: CreateAxiosDefaults) => {
    net.createConfig = config;
    const instance = actual.default.create({ ...config, adapter: net.adapter as unknown as AxiosAdapter });
    net.instance = instance;
    return instance;
  };
  return { ...actual, default: { ...actual.default, create } };
});

type Service = typeof import('@/services/api').apiService;

const adapter = net.adapter as unknown as ReturnType<typeof vi.fn<(config: InternalAxiosRequestConfig) => Promise<AxiosResponse>>>;

function ok(config: InternalAxiosRequestConfig, data: unknown, status = 200): Promise<AxiosResponse> {
  return Promise.resolve({ data, status, statusText: 'OK', headers: {}, config });
}

function fail(config: InternalAxiosRequestConfig, status: number): Promise<never> {
  const response = { data: { success: false }, status, statusText: 'ERR', headers: {}, config } as AxiosResponse;
  return Promise.reject(new AxiosError(`Request failed with status code ${status}`, 'ERR_BAD_RESPONSE', config, null, response));
}

function networkError(config: InternalAxiosRequestConfig): Promise<never> {
  return Promise.reject(new AxiosError('Network Error', 'ERR_NETWORK', config));
}

function authHeader(config: InternalAxiosRequestConfig) {
  return AxiosHeaders.from(config.headers).get('Authorization');
}

function jwt(payload: object) {
  return `header.${btoa(JSON.stringify(payload))}.signature`;
}

let apiService: Service;
let instance: AxiosInstance;

async function loadService() {
  vi.resetModules();
  const mod = await import('@/services/api');
  instance = net.instance as AxiosInstance;
  return mod;
}

beforeEach(async () => {
  localStorage.clear();
  adapter.mockReset();
  vi.stubEnv('VITE_API_URL', '');
  ({ apiService } = await loadService());
});

afterEach(() => {
  vi.unstubAllEnvs();
  vi.restoreAllMocks();
});

describe('ApiService configuration', () => {
  it('falls back to the local auth backend when VITE_API_URL is not set', () => {
    expect(net.createConfig).toEqual({
      baseURL: 'http://localhost:8081',
      headers: { 'Content-Type': 'application/json' },
      timeout: 10000,
    });
  });

  it('uses VITE_API_URL as the base URL when set', async () => {
    vi.stubEnv('VITE_API_URL', 'https://auth.example.test');
    const mod = await loadService();

    expect(net.createConfig).toMatchObject({ baseURL: 'https://auth.example.test' });
    // export default e export nomeado são a mesma instância
    expect(mod.default).toBe(mod.apiService);
  });
});

describe('ApiService endpoints', () => {
  const cases: Array<[string, (s: Service) => Promise<unknown>, string, object]> = [
    ['register', (s) => s.register({ email: 'a@example.com', username: 'a', password: 'P4ss!word', confirmPassword: 'P4ss!word' }), '/api/auth/register', { email: 'a@example.com', username: 'a', password: 'P4ss!word', confirmPassword: 'P4ss!word' }],
    ['refreshToken', (s) => s.refreshToken({ refreshToken: 'r1' }), '/api/auth/refresh', { refreshToken: 'r1' }],
    ['logout', (s) => s.logout({ refreshToken: 'r1' }), '/api/auth/logout', { refreshToken: 'r1' }],
    ['forgotPassword', (s) => s.forgotPassword({ email: 'a@example.com' }), '/api/auth/forgot-password', { email: 'a@example.com' }],
    ['resetPassword', (s) => s.resetPassword({ token: 't', password: 'P4ss!word', confirmPassword: 'P4ss!word' }), '/api/auth/reset-password', { token: 't', password: 'P4ss!word', confirmPassword: 'P4ss!word' }],
  ];

  it.each(cases)('%s posts the request body to %s', async (_name, call, url, body) => {
    adapter.mockImplementation((config) => ok(config, { success: true, message: 'ok' }));

    const response = await call(apiService);

    expect(adapter).toHaveBeenCalledTimes(1);
    const config = adapter.mock.calls[0][0];
    expect(config.method).toBe('post');
    expect(config.url).toBe(url);
    expect(config.baseURL).toBe('http://localhost:8081');
    expect(config.timeout).toBe(10000);
    expect(JSON.parse(config.data as string)).toEqual(body);
    expect(response).toMatchObject({ status: 200, data: { success: true, message: 'ok' } });
  });

  it('login logs the attempt and posts the credentials', async () => {
    const log = vi.spyOn(console, 'log').mockImplementation(() => {});
    adapter.mockImplementation((config) => ok(config, { success: true, data: { accessToken: 'a1' } }));

    const response = await apiService.login({ identifier: 'alice', password: 'secret' });

    expect(log).toHaveBeenCalledWith('[ApiService] Attempting login...');
    const config = adapter.mock.calls[0][0];
    expect(config.url).toBe('/api/auth/login');
    expect(JSON.parse(config.data as string)).toEqual({ identifier: 'alice', password: 'secret' });
    expect(response.data.data?.accessToken).toBe('a1');
  });
});

describe('request interceptor', () => {
  it('sends the stored access token as a Bearer header', async () => {
    localStorage.setItem('accessToken', 'stored-token');
    adapter.mockImplementation((config) => ok(config, {}));

    await apiService.logout({ refreshToken: 'r1' });

    expect(authHeader(adapter.mock.calls[0][0])).toBe('Bearer stored-token');
  });

  it('sends no Authorization header without a stored token', async () => {
    adapter.mockImplementation((config) => ok(config, {}));

    await apiService.forgotPassword({ email: 'a@example.com' });

    expect(authHeader(adapter.mock.calls[0][0])).toBeUndefined();
  });

  it('an error raised earlier in the request chain reaches the caller without a request', async () => {
    // Interceptor de request registrado depois roda antes; o erro dele chega a quem chamou e nada vai à rede
    const boom = new Error('request setup failed');
    const id = instance.interceptors.request.use(() => {
      throw boom;
    });

    await expect(apiService.logout({ refreshToken: 'r1' })).rejects.toBe(boom);
    expect(adapter).not.toHaveBeenCalled();
    instance.interceptors.request.eject(id);
  });
});

describe('response interceptor', () => {
  it('returns successful responses untouched', async () => {
    adapter.mockImplementation((config) => ok(config, { items: [1, 2] }));

    const response = await instance.get('/api/things');

    expect(response.data).toEqual({ items: [1, 2] });
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  it('rejects errors other than 401 without trying a refresh', async () => {
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) => fail(config, 500));

    await expect(instance.get('/api/things')).rejects.toMatchObject({ response: { status: 500 } });
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  it('rejects network errors (no response) without trying a refresh', async () => {
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) => networkError(config));

    await expect(instance.get('/api/things')).rejects.toMatchObject({ code: 'ERR_NETWORK' });
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  it('does not refresh on a 401 from an auth endpoint', async () => {
    localStorage.setItem('accessToken', 'old');
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) => fail(config, 401));

    vi.spyOn(console, 'log').mockImplementation(() => {});

    await expect(apiService.login({ identifier: 'alice', password: 'wrong' })).rejects.toMatchObject({
      response: { status: 401 },
    });
    expect(adapter).toHaveBeenCalledTimes(1);
    expect(localStorage.getItem('accessToken')).toBe('old');
    expect(localStorage.getItem('refreshToken')).toBe('r1');
  });

  it('treats a 401 on a request without url as refreshable', async () => {
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) => {
      if (config.url === '/api/auth/refresh') return ok(config, { data: { accessToken: 'fresh' } });
      return authHeader(config) === 'Bearer fresh' ? ok(config, 'retried') : fail(config, 401);
    });

    const response = await instance.request({ method: 'get' });

    expect(response.data).toBe('retried');
    expect(adapter).toHaveBeenCalledTimes(3);
  });

  it('rejects a 401 when there is no refresh token', async () => {
    adapter.mockImplementation((config) => fail(config, 401));

    await expect(instance.get('/api/things')).rejects.toMatchObject({ response: { status: 401 } });
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  it('refreshes the token and retries the original request with it', async () => {
    localStorage.setItem('accessToken', 'expired');
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) => {
      if (config.url === '/api/auth/refresh') {
        return ok(config, { success: true, data: { accessToken: 'fresh', refreshToken: 'r2' } });
      }
      return authHeader(config) === 'Bearer fresh' ? ok(config, { items: ['ok'] }) : fail(config, 401);
    });

    const response = await instance.get('/api/things');

    expect(response.data).toEqual({ items: ['ok'] });
    expect(localStorage.getItem('accessToken')).toBe('fresh');
    const urls = adapter.mock.calls.map(([config]) => config.url);
    expect(urls).toEqual(['/api/things', '/api/auth/refresh', '/api/things']);
    expect(JSON.parse(adapter.mock.calls[1][0].data as string)).toEqual({ refreshToken: 'r1' });
    expect(authHeader(adapter.mock.calls[2][0])).toBe('Bearer fresh');
  });

  it('does not retry a second time when the retried request is also 401', async () => {
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) =>
      config.url === '/api/auth/refresh' ? ok(config, { data: { accessToken: 'fresh' } }) : fail(config, 401),
    );

    await expect(instance.get('/api/things')).rejects.toMatchObject({ response: { status: 401 } });
    // pedido original, refresh e uma única nova tentativa
    expect(adapter).toHaveBeenCalledTimes(3);
  });

  it.each([
    ['no body', undefined],
    ['no data in the body', { success: false, message: 'no token' }],
    ['no access token in the data', { success: true, data: { refreshToken: 'r2' } }],
  ])('rejects the original 401 when the refresh answer has %s', async (_label, body) => {
    localStorage.setItem('accessToken', 'expired');
    localStorage.setItem('refreshToken', 'r1');
    adapter.mockImplementation((config) =>
      config.url === '/api/auth/refresh' ? ok(config, body) : fail(config, 401),
    );

    await expect(instance.get('/api/things')).rejects.toMatchObject({
      config: { url: '/api/things' },
      response: { status: 401 },
    });
    expect(adapter).toHaveBeenCalledTimes(2);
    // sem token novo, nada muda no armazenamento
    expect(localStorage.getItem('accessToken')).toBe('expired');
    expect(localStorage.getItem('refreshToken')).toBe('r1');
  });

  it('removes the stored tokens and rejects the original error when the refresh fails', async () => {
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {});
    localStorage.setItem('accessToken', 'expired');
    localStorage.setItem('refreshToken', 'refresh-secret');
    adapter.mockImplementation((config) => fail(config, 401));

    await expect(instance.get('/api/things')).rejects.toMatchObject({
      config: { url: '/api/things' },
      response: { status: 401 },
    });

    expect(adapter.mock.calls.map(([config]) => config.url)).toEqual(['/api/things', '/api/auth/refresh']);
    const printed = JSON.stringify(consoleError.mock.calls);
    expect(printed).toContain('Request failed with status code 401');
    expect(printed).not.toContain('refresh-secret');
    expect(localStorage.getItem('accessToken')).toBeNull();
    expect(localStorage.getItem('refreshToken')).toBeNull();
  });
});

describe('token helpers', () => {
  it('setAuthToken and getAuthToken store and read the access token', () => {
    expect(apiService.getAuthToken()).toBeNull();

    apiService.setAuthToken('abc');

    expect(localStorage.getItem('accessToken')).toBe('abc');
    expect(apiService.getAuthToken()).toBe('abc');
  });

  it('removeAuthToken clears both tokens and keeps other keys', () => {
    localStorage.setItem('accessToken', 'a');
    localStorage.setItem('refreshToken', 'r');
    localStorage.setItem('theme', 'dark');

    apiService.removeAuthToken();

    expect(localStorage.getItem('accessToken')).toBeNull();
    expect(localStorage.getItem('refreshToken')).toBeNull();
    expect(localStorage.getItem('theme')).toBe('dark');
  });

  describe('isTokenExpired', () => {
    const now = Math.floor(Date.now() / 1000);

    it('is false for a token whose exp is in the future', () => {
      expect(apiService.isTokenExpired(jwt({ sub: '1', exp: now + 3600 }))).toBe(false);
    });

    it('is true for a token whose exp is in the past', () => {
      expect(apiService.isTokenExpired(jwt({ sub: '1', exp: now - 60 }))).toBe(true);
    });

    it.each([
      ['a token without a payload part', 'not-a-jwt'],
      ['a payload that is not base64', 'header.%%%.signature'],
      ['a payload that is not JSON', `header.${btoa('not json')}.signature`],
    ])('is true for %s', (_label, token) => {
      expect(apiService.isTokenExpired(token)).toBe(true);
    });
  });
});
