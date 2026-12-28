import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AxiosError, AxiosHeaders } from 'axios';
import type { AxiosAdapter, AxiosInstance, AxiosResponse, CreateAxiosDefaults, InternalAxiosRequestConfig } from 'axios';

// O axios de verdade roda (merge de config, headers); só a rede é trocada por um adapter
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

function authHeader(config: InternalAxiosRequestConfig) {
  return AxiosHeaders.from(config.headers).get('Authorization');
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

// Esta tela não tem sessão: os tokens passam por ela só em memória, a caminho da aplicação principal
describe('ApiService without a session', () => {
  it('sends no Authorization header, even with a token an older version stored', async () => {
    localStorage.setItem('accessToken', 'old-access');
    adapter.mockImplementation((config) => ok(config, {}));

    await apiService.forgotPassword({ email: 'a@example.com' });

    expect(authHeader(adapter.mock.calls[0][0])).toBeUndefined();
  });

  it('hands a 401 to the caller without trying to renew a stored session', async () => {
    localStorage.setItem('refreshToken', 'old-refresh');
    adapter.mockImplementation((config) => fail(config, 401));

    await expect(instance.get('/api/things')).rejects.toMatchObject({
      config: { url: '/api/things' },
      response: { status: 401 },
    });
    expect(adapter).toHaveBeenCalledTimes(1);
  });
});
