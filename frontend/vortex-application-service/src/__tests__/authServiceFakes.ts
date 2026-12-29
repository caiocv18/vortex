import { AxiosError, AxiosHeaders, type AxiosRequestConfig, type InternalAxiosRequestConfig } from 'axios'

// Resposta do POST /api/auth/refresh no formato do serviço de autorização
export function refreshResponse(accessToken: string, refreshToken: string) {
  return {
    data: {
      success: true,
      message: 'Token refreshed successfully',
      data: {
        accessToken,
        refreshToken,
        tokenType: 'Bearer',
        expiresIn: 900,
        user: {
          id: '1',
          email: 'ana@vortex.dev',
          username: 'ana',
          roles: ['USER'],
          isActive: true,
          isVerified: true,
        },
      },
    },
    status: 200,
    statusText: 'OK',
    headers: {},
    config: {},
  }
}

// Serviço de autorização que responde com erro. Implementação para axios.post: como no axios de verdade, o erro leva
// o corpo da requisição (o refresh token) em config.data.
function answeringWith(status: number) {
  return (_url: string, body?: unknown): Promise<never> => {
    const config: InternalAxiosRequestConfig = { headers: new AxiosHeaders(), data: JSON.stringify(body) }
    return Promise.reject(
      new AxiosError(`Request failed with status code ${status}`, undefined, config, {}, {
        status,
        statusText: String(status),
        headers: {},
        config,
        data: { success: false },
      }),
    )
  }
}

// Sessão recusada: refresh token revogado, vencido ou já trocado
export const refusingAuthService = answeringWith(401)

// Falha do serviço, sem dizer nada sobre a sessão: banco fora, por exemplo
export const failingAuthService = answeringWith(500)

// Serviço de autorização que aceita a conexão e nunca responde (container pausado, JVM travada).
// Implementação para axios.post: a promise nunca se resolve; `signals` guarda o AbortSignal que
// cada chamada recebeu, para o teste conferir que o app abortou a requisição.
export function hangingAuthService() {
  const signals: AbortSignal[] = []
  const post = (_url: string, _body?: unknown, config?: AxiosRequestConfig) => {
    if (config?.signal) {
      signals.push(config.signal as AbortSignal)
    }
    return new Promise<never>(() => undefined)
  }
  return { post, signals }
}
