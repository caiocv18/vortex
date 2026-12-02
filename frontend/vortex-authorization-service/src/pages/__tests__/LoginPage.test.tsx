import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { LoginPage } from '@/pages/LoginPage';

// O LoginForm tem testes próprios; aqui só interessa que a página o mostra ao lado da marca
vi.mock('@/components/LoginForm', () => ({
  LoginForm: () => <form aria-label="Login form" />,
}));

describe('LoginPage', () => {
  beforeEach(() => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllEnvs();
    document.documentElement.removeAttribute('style');
  });

  it('mostra a marca, os destaques e o formulário de login', () => {
    render(<LoginPage />);

    expect(screen.getByRole('heading', { level: 1, name: 'Vortex' })).toBeInTheDocument();
    expect(screen.getByText('Sistema de Controle de Estoque')).toBeInTheDocument();
    for (const feature of [
      'Controle em Tempo Real',
      'Relatórios Avançados',
      'Segurança Total',
      'Alta Performance',
    ]) {
      expect(screen.getByRole('heading', { level: 3, name: feature })).toBeInTheDocument();
    }
    expect(screen.getByRole('form', { name: 'Login form' })).toBeInTheDocument();
  });

  it('aplica o tema de VITE_THEME_COLOR no :root', () => {
    vi.stubEnv('VITE_THEME_COLOR', 'vermelho');

    render(<LoginPage />);

    expect(document.documentElement.style.getPropertyValue('--primary-color')).toBe('#ef4444');
    expect(console.log).toHaveBeenCalledWith('🎨 [Auth Theme] Applied Vermelho theme (vermelho)');
  });
});
