import { createContext, useCallback, useContext, useMemo, useReducer, useEffect, ReactNode } from 'react';
import {
  User,
  LoginRequest,
  RegisterRequest,
  ForgotPasswordRequest,
  ResetPasswordRequest,
  AuthContextType
} from '@/types/auth';
import { apiService } from '@/services/api';
import { buildAuthRedirectUrl, getReturnUrl } from '@/utils/authRedirect';
import toast from 'react-hot-toast';

interface AuthState {
  user: User | null;
  isAuthenticated: boolean;
  isLoading: boolean;
}

type AuthAction =
  | { type: 'AUTH_START' }
  | { type: 'AUTH_SUCCESS'; payload: User }
  | { type: 'AUTH_FAILURE' };

type AuthCall = () => ReturnType<typeof apiService.login>;

// Login and registration share the whole flow: report the outcome and redirect to the main
// application with the auth data (format in src/utils/authRedirect.ts). The tokens only pass
// through memory: this app has no session of its own and never stores them
async function authenticate(
  dispatch: (action: AuthAction) => void,
  call: AuthCall,
  messages: { success: string; logLabel: string; fallback: string }
): Promise<void> {
  try {
    dispatch({ type: 'AUTH_START' });

    const response = await call();
    const { accessToken, refreshToken, user } = response.data.data!;

    dispatch({ type: 'AUTH_SUCCESS', payload: user });

    toast.success(messages.success);

    window.location.href = buildAuthRedirectUrl(getReturnUrl(), { accessToken, refreshToken, user });
  } catch (error) {
    // Only the name and the message, which already has the status: the axios error also carries the request, whose
    // body holds the password
    console.error(`[AuthContext] ${messages.logLabel} failed:`, String(error));
    dispatch({ type: 'AUTH_FAILURE' });

    toast.error(getApiErrorMessage(error, messages.fallback));

    throw error;
  }
}

const initialState: AuthState = {
  user: null,
  isAuthenticated: false,
  isLoading: false, // Changed to false to prevent initial loading state
};

function authReducer(state: AuthState, action: AuthAction): AuthState {
  switch (action.type) {
    case 'AUTH_START':
      return { ...state, isLoading: true };
    case 'AUTH_SUCCESS':
      return {
        ...state,
        user: action.payload,
        isAuthenticated: true,
        isLoading: false,
      };
    case 'AUTH_FAILURE':
      return {
        ...state,
        user: null,
        isAuthenticated: false,
        isLoading: false,
      };
    // No default: the switch covers every AuthAction, and TypeScript reports a new action left out
  }
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

// Erro do axios com o envelope da API { success, message, data } (ex.: 401 "Invalid credentials")
type ApiErrorLike = { response?: { data?: { message?: string } } } | null | undefined;

function getApiErrorMessage(error: unknown, fallback: string): string {
  return (error as ApiErrorLike)?.response?.data?.message || fallback;
}

// Older versions of this app kept both tokens in localStorage, and they stay there until something removes them
function clearStoredTokens(): void {
  try {
    localStorage.removeItem('accessToken');
    localStorage.removeItem('refreshToken');
  } catch {
    // Storage blocked by the browser: nothing to clear, and an error here would take the whole page down
  }
}

interface AuthProviderProps {
  children: ReactNode;
}

export function AuthProvider({ children }: Readonly<AuthProviderProps>) {
  const [state, dispatch] = useReducer(authReducer, initialState);

  useEffect(clearStoredTokens, []);

  // The handlers below only use dispatch (stable), so useCallback keeps them stable across renders
  // and the memoized context value changes only when the state does
  const login = useCallback(
    (request: LoginRequest): Promise<void> =>
      authenticate(dispatch, () => apiService.login(request), {
        success: 'Login successful!',
        logLabel: 'Login',
        fallback: 'Login failed. Please try again.',
      }),
    []
  );

  const register = useCallback(
    (request: RegisterRequest): Promise<void> =>
      authenticate(dispatch, () => apiService.register(request), {
        success: 'Registration successful!',
        logLabel: 'Registration',
        fallback: 'Registration failed. Please try again.',
      }),
    []
  );

  const forgotPassword = useCallback(async (request: ForgotPasswordRequest): Promise<void> => {
    try {
      await apiService.forgotPassword(request);
      toast.success('Password reset instructions have been sent to your email');
    } catch (error) {
      const message = getApiErrorMessage(error, 'Failed to send reset email');
      toast.error(message);
      throw error;
    }
  }, []);

  // Identidade estável: o LoginForm o lista nas dependências do useEffect
  const forceReset = useCallback((): void => {
    console.log('[AuthContext] Force reset called');
    dispatch({ type: 'AUTH_FAILURE' });
  }, []);

  const resetPassword = useCallback(async (request: ResetPasswordRequest): Promise<void> => {
    try {
      await apiService.resetPassword(request);
      toast.success('Password reset successful! You can now login with your new password.');
    } catch (error) {
      const message = getApiErrorMessage(error, 'Password reset failed');
      toast.error(message);
      throw error;
    }
  }, []);

  const value = useMemo<AuthContextType>(() => ({
    user: state.user,
    isAuthenticated: state.isAuthenticated,
    isLoading: state.isLoading,
    login,
    register,
    forgotPassword,
    resetPassword,
    forceReset,
  }), [state, login, register, forgotPassword, resetPassword, forceReset]);

  // React 19: o próprio contexto serve de provider
  return <AuthContext value={value}>{children}</AuthContext>;
}

// O hook mora junto do provider de propósito (4 consumidores importam daqui); o custo é só o
// Fast Refresh recarregar a página inteira ao editar este arquivo
// eslint-disable-next-line react-refresh/only-export-components
export function useAuth(): AuthContextType {
  const context = useContext(AuthContext);
  if (context === undefined) {
    throw new Error('useAuth must be used within an AuthProvider');
  }
  return context;
}