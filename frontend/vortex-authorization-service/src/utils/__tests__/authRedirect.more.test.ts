import { afterEach, describe, expect, it, vi } from 'vitest';
import { DEFAULT_MAIN_APP_URL, getReturnUrl, RETURN_URL_STORAGE_KEY } from '@/utils/authRedirect';

// sessionStorage bloqueado (modo privado, política do navegador): getItem lança SecurityError
describe('getReturnUrl com o sessionStorage indisponível', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    sessionStorage.clear();
    window.history.replaceState(null, '', '/');
  });

  it('cai na aplicação principal, sem lançar, quando a leitura do retorno guardado falha', () => {
    window.history.replaceState(null, '', '/login');
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('The operation is insecure.', 'SecurityError');
    });

    expect(getReturnUrl()).toBe(DEFAULT_MAIN_APP_URL);
    expect(getItem).toHaveBeenCalledWith(RETURN_URL_STORAGE_KEY);
  });

  it('ainda usa o ?returnUrl= da URL atual quando o armazenamento está bloqueado', () => {
    const returnUrl = `${DEFAULT_MAIN_APP_URL}/produtos?page=2`;
    window.history.replaceState(null, '', `/login?returnUrl=${encodeURIComponent(returnUrl)}`);
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('The operation is insecure.', 'SecurityError');
    });

    expect(getReturnUrl()).toBe(returnUrl);
    // O ?returnUrl= aceito vem antes do guardado: nem chega a ler o armazenamento
    expect(getItem).not.toHaveBeenCalled();
  });
});
