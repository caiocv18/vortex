import { afterEach, describe, expect, it, vi } from 'vitest';
import { renderHook } from '@testing-library/react';
import { useTheme } from '@/hooks/useTheme';
import type { AuthColorTheme } from '@/themes/colorThemes';

// Todos os temas do catálogo usam hex de 6 dígitos; o tema "fora-do-padrao" injeta valores que o
// hexToRgb não reconhece, para provar o fallback '0 0 0' em vez de gravar NaN no :root
vi.mock('@/themes/colorThemes', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/themes/colorThemes')>();
  const base = actual.authColorThemes.azul;
  const outOfPattern: AuthColorTheme = {
    ...base,
    name: 'fora-do-padrao',
    displayName: 'Fora do padrão',
    primary: { ...base.primary, 500: '#fff', 600: 'rgb(1, 2, 3)' },
    secondary: { ...base.secondary, 500: 'blue' },
  };
  return {
    ...actual,
    getAuthThemeByName: (name: string) =>
      name === 'fora-do-padrao' ? outOfPattern : actual.getAuthThemeByName(name),
  };
});

function rootVar(name: string): string {
  return document.documentElement.style.getPropertyValue(name);
}

describe('useTheme (cores fora do hex de 6 dígitos)', () => {
  afterEach(() => {
    vi.unstubAllEnvs();
    vi.restoreAllMocks();
    document.documentElement.removeAttribute('style');
  });

  it('grava "0 0 0" para o Tailwind quando a cor não é hex de 6 dígitos, e converte as demais', () => {
    vi.spyOn(console, 'log').mockImplementation(() => {});
    vi.stubEnv('VITE_THEME_COLOR', 'fora-do-padrao');

    const { result } = renderHook(() => useTheme());

    expect(result.current.themeName).toBe('fora-do-padrao');
    expect(rootVar('--vx-primary-500')).toBe('0 0 0');
    expect(rootVar('--vx-primary-600')).toBe('0 0 0');
    expect(rootVar('--vx-secondary-500')).toBe('0 0 0');
    // As cores válidas do mesmo tema continuam convertidas (azul: primary-50 #eff6ff, secondary-600 #0284c7)
    expect(rootVar('--vx-primary-50')).toBe('239 246 255');
    expect(rootVar('--vx-secondary-600')).toBe('2 132 199');
    expect(console.log).toHaveBeenCalledWith('🎨 [Auth Theme] Applied Fora do padrão theme (fora-do-padrao)');
  });
});
