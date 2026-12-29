import axios, { AxiosHeaders, type AxiosError, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import { Configuration } from './generated'
import { redirectToLoginPage } from './authService'
import { useAuthStore } from '@/stores/auth'

// URLs do serviço de autorização: fonte única em ./authService
export { AUTH_BACKEND_URL, AUTH_FRONTEND_URL, AUTH_REFRESH_URL } from './authService'

// Configuração base do axios
// Detectar automaticamente o ambiente. Toda base termina em /api: no contrato ele fica no servers, e não nos paths,
// então o cliente gerado chama /produtos, e não /api/produtos
const getApiBaseUrl = () => {
  // Se variável de ambiente estiver definida, usar ela
  if (import.meta.env.VITE_API_BASE_URL) {
    return import.meta.env.VITE_API_BASE_URL
  }

  // Se estivermos rodando no Docker (porta 3000) ou em produção, a API está na mesma origem da página
  if (window.location.port === '3000' ||
      (import.meta.env.PROD && !window.location.hostname.includes('localhost'))) {
    return `${window.location.origin}/api`
  }

  // Padrão para desenvolvimento local
  return 'http://localhost:8080/api'
}

const baseURL = getApiBaseUrl()

console.log('API Base URL:', baseURL)

export const apiClient = axios.create({
  baseURL: baseURL,
  timeout: 30000,
  headers: {
    'Content-Type': 'application/json',
    'Accept': 'application/json'
  },
  // Garantir que o axios use as credenciais
  withCredentials: false
})

// Requisição que já passou por uma tentativa de renovação de sessão
type SessionRetryConfig = InternalAxiosRequestConfig & { _sessionRetried?: boolean }

// Interceptor para adicionar token
apiClient.interceptors.request.use(
  (config) => {
    // Adicionar token de autenticação se disponível
    const token = localStorage.getItem('accessToken')

    if (token) {
      // Garantir que headers existe
      if (!config.headers) {
        config.headers = new AxiosHeaders()
      }
      config.headers.Authorization = `Bearer ${token}`
    }

    return config
  },
  (error) => {
    console.error('Request Error:', error)
    return Promise.reject(error)
  }
)

// Sessão perdida de vez: limpa os tokens e manda para o login (comportamento anterior ao refresh)
function endSessionAndRedirect(): void {
  console.log('🔐 [API Error] Unauthorized access, redirecting to login...')
  localStorage.removeItem('accessToken')
  localStorage.removeItem('refreshToken')
  redirectToLoginPage()
}

// 401: o access token expirou (15 min). Renova a sessão UMA vez e repete a requisição
async function renewSessionAndRetry(error: AxiosError): Promise<AxiosResponse> {
  const original = error.config as SessionRetryConfig | undefined

  if (original && !original._sessionRetried) {
    original._sessionRetried = true
    // attemptTokenRefresh é single-flight: 401 simultâneos esperam a mesma renovação
    const refresh = await useAuthStore().attemptTokenRefresh()
    if (refresh === 'renewed') {
      console.log('🔄 [API Error] Session refreshed, retrying request:', original.url)
      // O interceptor de requisição coloca o access token novo no header
      return apiClient.request(original)
    }
    if (refresh === 'unavailable') {
      // A sessão pode estar boa: fica guardada, e quem chamou recebe o erro desta requisição
      throw error
    }
  }

  // Refresh recusado, ou a requisição repetida voltou 401: nunca tenta de novo
  endSessionAndRedirect()
  throw error
}

// Interceptor para tratamento de erros
apiClient.interceptors.response.use(
  (response) => {
    // Log de sucesso
    console.log('✅ [API Response] Success:', {
      url: response.config.url,
      status: response.status,
      hasData: !!response.data
    })
    return response
  },
  async (error: AxiosError) => {
    if (error.response) {
      // Erro de resposta do servidor
      console.error('❌ [API Error] Server response:', {
        url: error.config?.url,
        status: error.response.status,
        data: error.response.data
      })

      if (error.response.status === 401) {
        return renewSessionAndRetry(error)
      }
    } else if (error.request) {
      // Sem resposta do servidor
      console.error('❌ [API Error] Network error:', error.message)
    } else {
      // Erro ao configurar a requisição
      console.error('❌ [API Error] Request setup error:', error.message)
    }
    throw error
  }
)

// Função para obter headers com autenticação
const getAuthHeaders = () => {
  const token = localStorage.getItem('accessToken')
  if (token) {
    return {
      'Authorization': `Bearer ${token}`
    }
  }
  return {}
}

// Configuração para as APIs geradas
export const apiConfig = new Configuration({
  basePath: baseURL,
  // Função para obter o token dinamicamente
  accessToken: () => {
    const token = localStorage.getItem('accessToken')
    return token || ''
  },
  // Base options com headers de autenticação dinâmicos
  baseOptions: {
    get headers() {
      return getAuthHeaders()
    }
  }
})
