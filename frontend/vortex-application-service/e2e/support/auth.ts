import { randomUUID } from 'node:crypto'
import process from 'node:process'
import { fileURLToPath } from 'node:url'
// Same helper as the app (src/utils/url.ts imports nothing from Vite, so it runs under Playwright's Node)
import { withoutTrailingSlash } from '../../src/utils/url'

// Constantes de autenticação compartilhadas pelo setup (auth.setup.ts) e pelos specs.

/** Backend do serviço de autorização (Quarkus): register, login e refresh. */
export const AUTH_API_URL = withoutTrailingSlash(
  process.env.PLAYWRIGHT_AUTH_API_URL || 'http://localhost:8081',
)

/** Frontend de login (React), para onde o guard do router manda quem não tem sessão. */
export const AUTH_APP_URL = withoutTrailingSlash(
  process.env.PLAYWRIGHT_AUTH_APP_URL || 'http://localhost:3001',
)

/**
 * App principal para onde o login manda quem abriu o app de login direto, sem dizer de onde veio:
 * a VITE_MAIN_APP_URL com que ele foi compilado ou, sem ela, a 5173. Não acompanha a
 * PLAYWRIGHT_BASE_URL, porque o app de login não a conhece.
 */
export const LOGIN_DEFAULT_APP_URL = withoutTrailingSlash(
  process.env.PLAYWRIGHT_LOGIN_DEFAULT_APP_URL || 'http://localhost:5173',
)

/**
 * storageState gerado pelo projeto "setup". É o mesmo arquivo que playwright.config.ts
 * entrega aos projetos de browser (lá resolvido a partir do próprio config). Fica fora do git.
 */
export const AUTH_STATE_FILE = fileURLToPath(
  new URL('../../playwright/.auth/user.json', import.meta.url),
)

/** Chaves de localStorage que o app lê para considerar a sessão aberta. */
export const AUTH_STORAGE_KEYS = {
  accessToken: 'accessToken',
  refreshToken: 'refreshToken',
  user: 'vortex_user',
} as const

export interface TestUser {
  email: string
  username: string
  password: string
}

/**
 * Conta única por execução: o H2 do app zera a cada subida, o Postgres do auth não.
 * UUID do gerador criptográfico do Node: o id também compõe a senha (alerta js/insecure-randomness).
 */
export function newTestUser(): TestUser {
  const id = randomUUID()
  const username = `e2e_${id}`
  return {
    email: `${username}@vortex.test`,
    username,
    // Política de senha: maiúscula, minúscula, dígito, especial e 8 ou mais caracteres
    password: `E2e!${id}Aa1`,
  }
}
