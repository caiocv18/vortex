import { AxiosError, AxiosHeaders } from 'axios';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { LoginForm } from '@/components/LoginForm';

// Mesmo mock do LoginForm.test.tsx, com isLoading controlável por teste
const auth = vi.hoisted(() => ({
  login: vi.fn(),
  forceReset: vi.fn(),
  isLoading: false,
}));

vi.mock('@/contexts/AuthContext', () => ({
  useAuth: () => ({ login: auth.login, forceReset: auth.forceReset, isLoading: auth.isLoading }),
}));

function renderLoginForm() {
  render(
    <MemoryRouter>
      <LoginForm />
    </MemoryRouter>
  );
  return userEvent.setup();
}

function passwordToggle(): HTMLButtonElement {
  const button = screen.getByLabelText('Password').parentElement?.querySelector('button');
  if (!button) throw new Error('password toggle not found');
  return button;
}

async function fillValidForm(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText('Email or Username'), 'ana@vortex.dev');
  await user.type(screen.getByLabelText('Password'), 'segredo');
}

describe('LoginForm (estados, erros e navegação)', () => {
  beforeEach(() => {
    auth.login.mockReset();
    auth.forceReset.mockReset();
    auth.isLoading = false;
    localStorage.clear();
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
    localStorage.clear();
  });

  it('marks both fields as invalid and shows their messages on an empty submit', async () => {
    const user = renderLoginForm();
    const identifier = screen.getByLabelText('Email or Username');
    const password = screen.getByLabelText('Password');

    expect(identifier.className).toContain('border-gray-300');
    expect(password.className).toContain('border-gray-300');

    await user.click(screen.getByRole('button', { name: 'Sign In' }));

    expect(await screen.findByText('Email or username is required')).toBeInTheDocument();
    expect(screen.getByText('Password is required')).toBeInTheDocument();
    expect(identifier.className).toContain('border-red-300');
    expect(password.className).toContain('border-red-300');
    expect(auth.login).not.toHaveBeenCalled();
  });

  it('removes stale tokens from localStorage on mount', () => {
    localStorage.setItem('accessToken', 'velho');
    localStorage.setItem('refreshToken', 'velho-refresh');

    renderLoginForm();

    expect(localStorage.getItem('accessToken')).toBeNull();
    expect(localStorage.getItem('refreshToken')).toBeNull();
    expect(console.log).toHaveBeenCalledWith('[LoginForm] Cleared stale tokens on mount');
  });

  it('leaves localStorage alone when there are no tokens', () => {
    localStorage.setItem('theme', 'dark');

    renderLoginForm();

    expect(localStorage.getItem('theme')).toBe('dark');
    expect(console.log).not.toHaveBeenCalledWith('[LoginForm] Cleared stale tokens on mount');
  });

  it('forces a reset after 2 seconds when loading is stuck', () => {
    vi.useFakeTimers();
    auth.isLoading = true;

    renderLoginForm();
    act(() => {
      vi.advanceTimersByTime(1999);
    });
    expect(auth.forceReset).not.toHaveBeenCalled();

    act(() => {
      vi.advanceTimersByTime(1);
    });
    expect(auth.forceReset).toHaveBeenCalledTimes(1);
  });

  it('does not force a reset after the timeout when not loading', () => {
    vi.useFakeTimers();

    renderLoginForm();
    act(() => {
      vi.advanceTimersByTime(5000);
    });

    expect(auth.forceReset).not.toHaveBeenCalled();
  });

  it('clears the pending timeout on unmount', () => {
    vi.useFakeTimers();
    auth.isLoading = true;

    const { unmount } = render(
      <MemoryRouter>
        <LoginForm />
      </MemoryRouter>
    );
    unmount();
    vi.advanceTimersByTime(5000);

    expect(auth.forceReset).not.toHaveBeenCalled();
  });

  it('disables the form and offers a manual reset while the context is loading', async () => {
    auth.isLoading = true;
    const user = renderLoginForm();

    const submit = screen.getByRole('button', { name: 'Signing in...' });
    expect(submit).toBeDisabled();
    expect(screen.getByLabelText('Email or Username')).toBeDisabled();
    expect(screen.getByLabelText('Password')).toBeDisabled();
    expect(screen.getByLabelText('Remember me')).toBeDisabled();
    expect(passwordToggle()).toBeDisabled();

    await user.click(screen.getByRole('button', { name: 'Reset form (if stuck)' }));

    expect(auth.forceReset).toHaveBeenCalledTimes(1);
    expect(console.log).toHaveBeenCalledWith('[LoginForm] Manual reset triggered');
  });

  it('hides the manual reset when idle', () => {
    renderLoginForm();

    expect(screen.getByRole('button', { name: 'Sign In' })).toBeEnabled();
    expect(screen.queryByRole('button', { name: 'Reset form (if stuck)' })).not.toBeInTheDocument();
  });

  it('shows the submitting state until the login settles', async () => {
    let finishLogin: () => void = () => {};
    auth.login.mockImplementation(
      () =>
        new Promise<void>((resolve) => {
          finishLogin = resolve;
        })
    );
    const user = renderLoginForm();

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: 'Sign In' }));

    expect(await screen.findByRole('button', { name: 'Signing in...' })).toBeDisabled();
    expect(screen.getByLabelText('Email or Username')).toBeDisabled();
    expect(auth.login).toHaveBeenCalledWith({
      identifier: 'ana@vortex.dev',
      password: 'segredo',
      rememberMe: false,
    });

    await act(async () => {
      finishLogin();
    });

    expect(await screen.findByRole('button', { name: 'Sign In' })).toBeEnabled();
  });

  it('logs and swallows a rejected login without the password, re-enabling the form', async () => {
    auth.login.mockImplementation((request: unknown) =>
      Promise.reject(
        new AxiosError('Request failed with status code 401', AxiosError.ERR_BAD_REQUEST, {
          headers: new AxiosHeaders(),
          data: JSON.stringify(request),
        })
      )
    );
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {});
    const user = renderLoginForm();

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: 'Sign In' }));

    await vi.waitFor(() => expect(errorSpy).toHaveBeenCalledOnce());
    const printed = JSON.stringify(errorSpy.mock.calls);
    expect(printed).toContain('Request failed with status code 401');
    expect(printed).not.toContain('segredo');
    expect(await screen.findByRole('button', { name: 'Sign In' })).toBeEnabled();
  });

  it('toggles the password visibility', async () => {
    const user = renderLoginForm();
    const password = screen.getByLabelText('Password');

    expect(password).toHaveAttribute('type', 'password');
    await user.click(passwordToggle());
    expect(password).toHaveAttribute('type', 'text');
    await user.click(passwordToggle());
    expect(password).toHaveAttribute('type', 'password');
  });

  it('links to password recovery and registration', () => {
    renderLoginForm();

    expect(screen.getByRole('link', { name: 'Forgot password?' })).toHaveAttribute(
      'href',
      '/forgot-password'
    );
    expect(screen.getByRole('link', { name: 'Create one here' })).toHaveAttribute('href', '/register');
  });
});
