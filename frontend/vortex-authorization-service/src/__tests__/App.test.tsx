import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import type { ReactNode } from 'react';
import { useParams } from 'react-router';
import toast from 'react-hot-toast';
import App from '@/App';

// As páginas e o AuthProvider têm testes próprios: aqui só interessa qual página cada rota mostra.
// O AuthProvider de verdade chama a API na montagem; o stub só marca que envolve as rotas
vi.mock('@/contexts/AuthContext', () => ({
  AuthProvider: ({ children }: { children: ReactNode }) => (
    <div data-testid="auth-provider">{children}</div>
  ),
}));

vi.mock('@/pages/LoginPage', () => ({
  LoginPage: () => <h1>Login page</h1>,
}));

vi.mock('@/pages/RegisterPage', () => ({
  RegisterPage: () => <h1>Register page</h1>,
}));

vi.mock('@/pages/ForgotPasswordPage', () => ({
  ForgotPasswordPage: () => <h1>Forgot password page</h1>,
}));

vi.mock('@/pages/ResetPasswordPage', () => ({
  ResetPasswordPage: function ResetPasswordPageStub() {
    const { token } = useParams<{ token: string }>();
    return <h1>Reset password page for {token}</h1>;
  },
}));

// O App usa BrowserRouter: a rota inicial é a URL do jsdom
function renderAt(path: string) {
  window.history.replaceState(null, '', path);
  render(<App />);
}

describe('App (rotas)', () => {
  beforeEach(() => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    act(() => {
      toast.remove();
    });
    document.documentElement.removeAttribute('style');
    window.history.replaceState(null, '', '/');
  });

  it.each([
    ['/login', 'Login page'],
    ['/register', 'Register page'],
    ['/forgot-password', 'Forgot password page'],
  ])('mostra a página certa em %s, dentro do AuthProvider', (path, heading) => {
    renderAt(path);

    const page = screen.getByRole('heading', { name: heading });
    expect(page).toBeInTheDocument();
    expect(screen.getByTestId('auth-provider')).toContainElement(page);
    expect(screen.getAllByRole('heading')).toHaveLength(1);
    expect(window.location.pathname).toBe(path);
  });

  it('passa o token da URL para a página de redefinição de senha', () => {
    renderAt('/reset-password/token-abc');

    expect(screen.getByRole('heading', { name: 'Reset password page for token-abc' })).toBeInTheDocument();
  });

  it.each(['/', '/rota-que-nao-existe', '/reset-password'])(
    'redireciona %s para /login',
    (path) => {
      renderAt(path);

      expect(screen.getByRole('heading', { name: 'Login page' })).toBeInTheDocument();
      expect(window.location.pathname).toBe('/login');
    }
  );

  it('aplica o tema na carga e monta o Toaster que mostra as notificações', async () => {
    vi.stubEnv('VITE_THEME_COLOR', 'azul');
    // O toast consulta prefers-reduced-motion, e o jsdom não tem matchMedia
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: false,
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
    }));
    try {
      renderAt('/login');

      expect(document.documentElement.style.getPropertyValue('--primary-color')).toBe('#3b82f6');

      act(() => {
        toast.success('Login successful!');
      });

      expect(await screen.findByText('Login successful!')).toBeInTheDocument();
    } finally {
      vi.unstubAllEnvs();
      vi.unstubAllGlobals();
    }
  });
});
