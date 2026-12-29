import { test, expect, type APIRequestContext, type Locator, type Page } from '@playwright/test'
import {
  AUTH_API_URL,
  AUTH_APP_URL,
  AUTH_STORAGE_KEYS,
  LOGIN_DEFAULT_APP_URL,
  newTestUser,
  type TestUser,
} from './support/auth'

// O login de ponta a ponta, só pela tela: o auth.setup.ts entra pela API e escreve o localStorage,
// então nenhum outro spec passa pelos formulários do app de login nem pela volta dele.
// Os testes olham o que a pessoa vê (página, menu, URL limpa) e nunca como a sessão viaja entre os
// dois apps: trocar esse formato não pode quebrar o spec.

// Com 5 senhas erradas do mesmo IP em 15 minutos, o serviço barra até a senha certa, e a única marca
// na falha seria a URL do login
const RATE_LIMIT_HINT =
  'Entrar com a senha certa tem de voltar ao app. Se parou no login, confira o limite de senhas erradas por IP (e2e/README.md)'

async function expectAuthPage(page: Page, path: string, heading: string) {
  await expect(page).toHaveURL(
    (url) => url.origin === new URL(AUTH_APP_URL).origin && url.pathname === path,
  )
  await expect(page.getByRole('heading', { name: heading })).toBeVisible()
}

const expectLoginPage = (page: Page) => expectAuthPage(page, '/login', 'Welcome Back')

/** App aberto e logado em `url`, com o conteúdo da página (`content`) na tela. */
async function expectSignedIn(page: Page, url: string, content: Locator, hint?: string) {
  // O prazo maior cobre a gravação da senha no serviço e a carga do outro app
  await expect(page, hint).toHaveURL(url, { timeout: 10000 })
  await expect(page.getByRole('navigation').getByText('Movimentação')).toBeVisible()
  await expect(content).toBeVisible()
  // De novo, com a página já montada: o router regrava a URL no fim da primeira navegação e pode
  // devolver os tokens a uma barra de endereço que já esteve limpa. A comparação é exata: query ou
  // fragmento que sobre reprova.
  await expect(page).toHaveURL(url)
}

async function register(page: Page, user: TestUser) {
  await page.getByLabel('Email Address').fill(user.email)
  await page.getByLabel('Username').fill(user.username)
  await page.getByLabel('Password', { exact: true }).fill(user.password)
  await page.getByLabel('Confirm Password').fill(user.password)
  await page.getByRole('button', { name: 'Create Account' }).click()
}

async function signIn(page: Page, email: string, password: string) {
  await page.getByLabel('Email or Username').fill(email)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: 'Sign In' }).click()
}

/** Sai pelo menu do usuário, que mostra de quem é a sessão. */
async function signOut(page: Page, user: TestUser) {
  const initial = user.username.charAt(0).toUpperCase()
  await page.getByRole('banner').getByRole('button', { name: initial, exact: true }).click()
  await expect(page.getByText(user.email)).toBeVisible()
  // exact: com o menu aberto, o nome acessível do avatar passa a incluir o texto do menu
  await page.getByRole('button', { name: 'Sair', exact: true }).click()
}

/** Único ponto que sabe onde o app guarda o refresh token. */
async function currentRefreshToken(page: Page): Promise<string> {
  const token = await page.evaluate(
    (key) => localStorage.getItem(key),
    AUTH_STORAGE_KEYS.refreshToken,
  )
  expect(token, 'o app logado precisa ter um refresh token').toBeTruthy()
  return token!
}

async function refreshStatus(request: APIRequestContext, refreshToken: string): Promise<number> {
  const response = await request.post(`${AUTH_API_URL}/api/auth/refresh`, {
    data: { refreshToken },
  })
  return response.status()
}

test.describe('Login pela tela', () => {
  // Contexto sem sessão: ignora o storageState que o projeto recebe do setup
  test.use({ storageState: { cookies: [], origins: [] } })

  test('cadastra, volta ao app, sai e entra de novo com a mesma conta', async ({
    page,
    request,
  }) => {
    const user = newTestUser()
    const productsHeading = page.getByRole('heading', { name: 'Produtos' })
    let closedSession = ''

    await test.step('visita sem sessão cai no login', async () => {
      await page.goto('/products')
      await expectLoginPage(page)
    })

    await test.step('cadastro volta logado para a página pedida, com a URL limpa', async () => {
      await page.getByRole('link', { name: 'Create one here' }).click()
      await expectAuthPage(page, '/register', 'Create Account')
      await register(page, user)
      await expectSignedIn(page, '/products', productsHeading)
      closedSession = await currentRefreshToken(page)
    })

    await test.step('sair pela tela cai no login', async () => {
      await signOut(page, user)
      await expectLoginPage(page)
    })

    await test.step('senha errada mostra o erro e fica no login', async () => {
      await signIn(page, user.email, `${user.password}x`)
      await expect(
        page.getByRole('status').filter({ hasText: 'Invalid credentials' }),
      ).toBeVisible()
      await expectLoginPage(page)
    })

    await test.step('entrar com a mesma conta volta ao app', async () => {
      await signIn(page, user.email, user.password)
      await expectSignedIn(page, '/products', productsHeading, RATE_LIMIT_HINT)
    })

    await test.step('o logout encerrou a primeira sessão no serviço', async () => {
      expect(await refreshStatus(request, closedSession)).toBe(401)
      // A sessão aberta responde 200 na mesma chamada: o 401 é do logout, e não de um pedido malfeito
      expect(await refreshStatus(request, await currentRefreshToken(page))).toBe(200)
    })
  })

  test('cadastro aberto direto termina no app principal', async ({ page }) => {
    await page.goto(`${AUTH_APP_URL}/register`)
    await expect(page.getByRole('heading', { name: 'Create Account' })).toBeVisible()
    await register(page, newTestUser())
    await expectSignedIn(
      page,
      `${LOGIN_DEFAULT_APP_URL}/`,
      page.getByText('Bem-vindo ao Sistema de Estoque'),
    )
  })
})
