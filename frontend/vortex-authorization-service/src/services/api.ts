import axios, { AxiosInstance, AxiosResponse } from 'axios';
import {
  LoginRequest,
  RegisterRequest,
  ForgotPasswordRequest,
  ResetPasswordRequest,
  LoginResponse,
  ApiResponse
} from '@/types/auth';

const API_BASE_URL = import.meta.env.VITE_API_URL || 'http://localhost:8081';

class ApiService {
  private readonly api: AxiosInstance;

  constructor() {
    this.api = axios.create({
      baseURL: API_BASE_URL,
      headers: {
        'Content-Type': 'application/json',
      },
      timeout: 10000,
    });
  }

  // Auth endpoints. Not async: axios' request() is itself async, so a failure still arrives as a
  // rejected promise and never as a synchronous throw
  login(request: LoginRequest): Promise<AxiosResponse<ApiResponse<LoginResponse>>> {
    console.log('[ApiService] Attempting login...');
    return this.api.post('/api/auth/login', request);
  }

  register(request: RegisterRequest): Promise<AxiosResponse<ApiResponse<LoginResponse>>> {
    return this.api.post('/api/auth/register', request);
  }

  forgotPassword(request: ForgotPasswordRequest): Promise<AxiosResponse<ApiResponse>> {
    return this.api.post('/api/auth/forgot-password', request);
  }

  resetPassword(request: ResetPasswordRequest): Promise<AxiosResponse<ApiResponse>> {
    return this.api.post('/api/auth/reset-password', request);
  }
}

export const apiService = new ApiService();
export default apiService;