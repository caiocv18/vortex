import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { ForgotPasswordPage } from '@/pages/ForgotPasswordPage';

// Validação do formulário (yup): com o e-mail inválido a página não chama a API
const auth = vi.hoisted(() => ({
  forgotPassword: vi.fn(),
}));

vi.mock('@/contexts/AuthContext', () => ({
  useAuth: () => ({ ...auth, isLoading: false }),
}));

function renderPage() {
  render(
    <MemoryRouter>
      <ForgotPasswordPage />
    </MemoryRouter>
  );
  return userEvent.setup();
}

describe('ForgotPasswordPage (validação do e-mail)', () => {
  beforeEach(() => {
    auth.forgotPassword.mockReset();
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    document.documentElement.removeAttribute('style');
  });

  it('mostra "Email is required" e marca o campo ao enviar vazio, sem chamar a API', async () => {
    const user = renderPage();
    const email = screen.getByLabelText('Email Address');
    expect(email).toHaveClass('border-gray-300');
    expect(email).not.toHaveClass('border-red-300');

    await user.click(screen.getByRole('button', { name: 'Send Reset Link' }));

    expect(await screen.findByText('Email is required')).toBeInTheDocument();
    expect(email).toHaveClass('border-red-300');
    expect(email).not.toHaveClass('border-gray-300');
    expect(auth.forgotPassword).not.toHaveBeenCalled();
    expect(screen.queryByRole('heading', { name: 'Check Your Email' })).not.toBeInTheDocument();
  });

  it('tira o erro e envia quando o e-mail é preenchido depois do envio vazio', async () => {
    auth.forgotPassword.mockResolvedValue(undefined);
    const user = renderPage();
    const email = screen.getByLabelText('Email Address');

    await user.click(screen.getByRole('button', { name: 'Send Reset Link' }));
    expect(await screen.findByText('Email is required')).toBeInTheDocument();

    await user.type(email, 'ana@vortex.dev');
    await user.click(screen.getByRole('button', { name: 'Send Reset Link' }));

    expect(await screen.findByRole('heading', { name: 'Check Your Email' })).toBeInTheDocument();
    expect(screen.queryByText('Email is required')).not.toBeInTheDocument();
    expect(auth.forgotPassword).toHaveBeenCalledExactlyOnceWith({ email: 'ana@vortex.dev' });
    expect(screen.getByRole('link', { name: 'Back to Login' })).toHaveAttribute('href', '/login');
  });
});
