import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router';
import { ResetPasswordPage } from '@/pages/ResetPasswordPage';

const auth = vi.hoisted(() => ({
  resetPassword: vi.fn(),
}));

vi.mock('@/contexts/AuthContext', () => ({
  useAuth: () => ({ ...auth, isLoading: false }),
}));

// navigate espionado: sem ele a página sem token sai da tela antes de dar para enviar o formulário,
// e o onSubmit sem token não teria como ser exercitado
const navigate = vi.hoisted(() => vi.fn());

vi.mock('react-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react-router')>()),
  useNavigate: () => navigate,
}));

const NEW_PASSWORD = 'NovaSenha1!';

function renderAt(path: string) {
  render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/reset-password/:token" element={<ResetPasswordPage />} />
        <Route path="/reset-password" element={<ResetPasswordPage />} />
      </Routes>
    </MemoryRouter>
  );
  return userEvent.setup();
}

describe('ResetPasswordPage (sem token na URL)', () => {
  beforeEach(() => {
    auth.resetPassword.mockReset();
    navigate.mockReset();
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    document.documentElement.removeAttribute('style');
  });

  it('manda para /login quando a URL não traz o token', () => {
    renderAt('/reset-password');

    expect(navigate).toHaveBeenCalledExactlyOnceWith('/login');
  });

  it('não redireciona na carga quando o token está na URL', () => {
    renderAt('/reset-password/token-123');

    expect(screen.getByRole('heading', { name: 'Reset Password' })).toBeInTheDocument();
    expect(navigate).not.toHaveBeenCalled();
  });

  it('não chama a API nem mostra sucesso se o formulário for enviado sem token', async () => {
    const user = renderAt('/reset-password');

    await user.type(screen.getByLabelText('New Password'), NEW_PASSWORD);
    await user.type(screen.getByLabelText('Confirm New Password'), NEW_PASSWORD);
    await user.click(screen.getByRole('button', { name: 'Reset Password' }));

    // O envio terminou (botão de volta ao estado normal) sem chamar a API
    expect(await screen.findByRole('button', { name: 'Reset Password' })).toBeEnabled();
    expect(auth.resetPassword).not.toHaveBeenCalled();
    expect(screen.queryByRole('heading', { name: 'Password Reset Successful' })).not.toBeInTheDocument();
    // Só o redirecionamento da carga, nenhum outro (o de 3 s é da tela de sucesso)
    expect(navigate).toHaveBeenCalledExactlyOnceWith('/login');
  });

  it('mostra "Passwords must match" quando a confirmação difere, sem chamar a API', async () => {
    const user = renderAt('/reset-password/token-123');

    await user.type(screen.getByLabelText('New Password'), NEW_PASSWORD);
    await user.type(screen.getByLabelText('Confirm New Password'), 'OutraSenha1!');
    await user.click(screen.getByRole('button', { name: 'Reset Password' }));

    expect(await screen.findByText('Passwords must match')).toBeInTheDocument();
    expect(screen.getByLabelText('Confirm New Password')).toHaveClass('border-red-300');
    expect(auth.resetPassword).not.toHaveBeenCalled();
  });
});
