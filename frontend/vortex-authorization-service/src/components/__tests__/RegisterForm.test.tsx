import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router';
import { RegisterForm } from '@/components/RegisterForm';

// O formulário só usa register e isLoading do contexto; o AuthProvider real fica fora
const auth = vi.hoisted(() => ({
  register: vi.fn(),
  isLoading: false,
}));

vi.mock('@/contexts/AuthContext', () => ({
  useAuth: () => ({ register: auth.register, isLoading: auth.isLoading }),
}));

const STRONG_PASSWORD = 'Segredo#2026';

function renderRegisterForm() {
  render(
    <MemoryRouter>
      <RegisterForm />
    </MemoryRouter>
  );
  return userEvent.setup();
}

function toggleOf(input: HTMLElement): HTMLButtonElement {
  const button = input.parentElement?.querySelector('button');
  if (!button) throw new Error('password toggle not found');
  return button;
}

async function fillValidForm(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText('Email Address'), 'ana@vortex.dev');
  await user.type(screen.getByLabelText('Username'), 'ana_souza-1');
  await user.type(screen.getByLabelText('Password'), STRONG_PASSWORD);
  await user.type(screen.getByLabelText('Confirm Password'), STRONG_PASSWORD);
}

describe('RegisterForm', () => {
  beforeEach(() => {
    auth.register.mockReset();
    auth.isLoading = false;
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('shows every required message when submitted empty and does not register', async () => {
    const user = renderRegisterForm();

    await user.click(screen.getByRole('button', { name: 'Create Account' }));

    expect(await screen.findByText('Email is required')).toBeInTheDocument();
    expect(screen.getByText('Username is required')).toBeInTheDocument();
    expect(screen.getByText('Password is required')).toBeInTheDocument();
    expect(screen.getByText('Please confirm your password')).toBeInTheDocument();
    expect(screen.getByLabelText('Email Address').className).toContain('border-red-300');
    expect(screen.getByLabelText('Username').className).toContain('border-red-300');
    expect(auth.register).not.toHaveBeenCalled();
  });

  it('validates email and username while typing', async () => {
    const user = renderRegisterForm();

    await user.type(screen.getByLabelText('Email Address'), 'ana');
    expect(await screen.findByText('Must be a valid email')).toBeInTheDocument();

    await user.type(screen.getByLabelText('Username'), 'ab');
    expect(await screen.findByText('Username must be at least 3 characters')).toBeInTheDocument();

    await user.type(screen.getByLabelText('Username'), ' c');
    expect(
      await screen.findByText('Username can only contain letters, numbers, underscores, and hyphens')
    ).toBeInTheDocument();

    await user.clear(screen.getByLabelText('Username'));
    await user.type(screen.getByLabelText('Username'), 'a'.repeat(101));
    expect(await screen.findByText('Username must not exceed 100 characters')).toBeInTheDocument();
  });

  it('shows the live requirement list only after the password is typed', async () => {
    const user = renderRegisterForm();

    expect(screen.queryByText('At least 8 characters')).not.toBeInTheDocument();

    await user.type(screen.getByLabelText('Password'), 'abc');

    expect(screen.getByText('At least 8 characters')).toHaveClass('text-red-600');
    expect(screen.getByText('One lowercase letter')).toHaveClass('text-green-600');
    expect(await screen.findByText('Password must be at least 8 characters')).toBeInTheDocument();
  });

  it('rejects a confirmation that differs from the password', async () => {
    const user = renderRegisterForm();

    await user.type(screen.getByLabelText('Password'), STRONG_PASSWORD);
    await user.type(screen.getByLabelText('Confirm Password'), 'Outra#2026');

    expect(await screen.findByText('Passwords must match')).toBeInTheDocument();
  });

  it('registers with the whole form when it is valid', async () => {
    auth.register.mockResolvedValue(undefined);
    const user = renderRegisterForm();

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: 'Create Account' }));

    await vi.waitFor(() => expect(auth.register).toHaveBeenCalledTimes(1));
    expect(auth.register).toHaveBeenCalledWith({
      email: 'ana@vortex.dev',
      username: 'ana_souza-1',
      password: STRONG_PASSWORD,
      confirmPassword: STRONG_PASSWORD,
    });
    expect(screen.queryByText('Email is required')).not.toBeInTheDocument();
  });

  it('shows the submitting state until the registration settles', async () => {
    let finish: () => void = () => {};
    auth.register.mockImplementation(
      () =>
        new Promise<void>((resolve) => {
          finish = resolve;
        })
    );
    const user = renderRegisterForm();

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: 'Create Account' }));

    expect(await screen.findByRole('button', { name: 'Creating account...' })).toBeDisabled();
    expect(screen.getByLabelText('Email Address')).toBeDisabled();

    await act(async () => {
      finish();
    });

    expect(await screen.findByRole('button', { name: 'Create Account' })).toBeEnabled();
  });

  it('swallows a rejected registration and re-enables the form', async () => {
    auth.register.mockImplementation(() => Promise.reject(new Error('Email already registered')));
    const user = renderRegisterForm();

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: 'Create Account' }));

    await vi.waitFor(() => expect(auth.register).toHaveBeenCalledTimes(1));
    expect(await screen.findByRole('button', { name: 'Create Account' })).toBeEnabled();
    expect(screen.getByLabelText('Email Address')).toHaveValue('ana@vortex.dev');
  });

  it('disables every field while the context is loading', () => {
    auth.isLoading = true;
    renderRegisterForm();

    expect(screen.getByRole('button', { name: 'Creating account...' })).toBeDisabled();
    expect(screen.getByLabelText('Email Address')).toBeDisabled();
    expect(screen.getByLabelText('Username')).toBeDisabled();
    expect(screen.getByLabelText('Password')).toBeDisabled();
    expect(screen.getByLabelText('Confirm Password')).toBeDisabled();
    expect(toggleOf(screen.getByLabelText('Password'))).toBeDisabled();
  });

  it('toggles each password field independently', async () => {
    const user = renderRegisterForm();
    const password = screen.getByLabelText('Password');
    const confirm = screen.getByLabelText('Confirm Password');

    await user.click(toggleOf(password));

    expect(password).toHaveAttribute('type', 'text');
    expect(confirm).toHaveAttribute('type', 'password');

    await user.click(toggleOf(confirm));
    expect(confirm).toHaveAttribute('type', 'text');
  });

  it('links back to the sign-in page', () => {
    renderRegisterForm();

    expect(screen.getByRole('link', { name: 'Sign in here' })).toHaveAttribute('href', '/login');
  });
});
