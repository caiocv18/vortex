import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { RegisterPage } from '@/pages/RegisterPage';

// O RegisterForm tem testes próprios; aqui só interessa que a página o mostra ao lado dos benefícios
vi.mock('@/components/RegisterForm', () => ({
  RegisterForm: () => <form aria-label="Register form" />,
}));

describe('RegisterPage', () => {
  beforeEach(() => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllEnvs();
    document.documentElement.removeAttribute('style');
  });

  it('mostra o formulário de cadastro e a lista de benefícios', () => {
    render(<RegisterPage />);

    expect(screen.getByRole('form', { name: 'Register form' })).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Join Vortex' })).toBeInTheDocument();
    expect(screen.getByText('Take control of your inventory management')).toBeInTheDocument();
    for (const benefit of [
      'Free to Start',
      'Lightning Fast',
      'Powerful Analytics',
      'Enterprise Security',
      '24/7 Support',
    ]) {
      expect(screen.getByRole('heading', { level: 3, name: benefit })).toBeInTheDocument();
    }
  });

  it('aplica o tema de VITE_THEME_COLOR no :root', () => {
    vi.stubEnv('VITE_THEME_COLOR', 'laranja');

    render(<RegisterPage />);

    expect(document.documentElement.style.getPropertyValue('--primary-color')).toBe('#f97316');
    expect(console.log).toHaveBeenCalledWith('🎨 [Auth Theme] Applied Laranja theme (laranja)');
  });
});
