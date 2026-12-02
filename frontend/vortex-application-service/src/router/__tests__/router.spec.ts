import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const authStore = vi.hoisted(() => ({
  isAuthenticated: false,
  initializeAuth: vi.fn(),
  redirectToAuth: vi.fn(),
}))
const handOff = vi.hoisted(() => vi.fn())

vi.mock('@/stores/auth', () => ({ useAuthStore: () => authStore }))
vi.mock('@/utils/authCallback', () => ({ awaitAuthHandOff: handOff }))
// As views reais puxam Vuetify e stores; aqui só a navegação importa
vi.mock('../../views/HomeView.vue', () => ({ default: { name: 'HomeView', render: () => null } }))
vi.mock('../../views/ProductTypesView.vue', () => ({ default: { name: 'ProductTypesView', render: () => null } }))
vi.mock('../../views/ProductsView.vue', () => ({ default: { name: 'ProductsView', render: () => null } }))
vi.mock('../../views/MovementsView.vue', () => ({ default: { name: 'MovementsView', render: () => null } }))
vi.mock('../../views/ReportsView.vue', () => ({ default: { name: 'ReportsView', render: () => null } }))

const { default: router } = await import('@/router')

// Cada teste navega para um destino novo; o roteador é o mesmo objeto do módulo
let visit = 0
function go(path: string) {
  visit++
  return router.push({ path, query: { visit: String(visit) } })
}

describe('router', () => {
  beforeEach(() => {
    authStore.isAuthenticated = false
    authStore.initializeAuth.mockReset()
    authStore.redirectToAuth.mockReset()
    handOff.mockReset().mockResolvedValue(false)
    localStorage.clear()
    vi.spyOn(console, 'log').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('declares every page as a protected route with its title', () => {
    const routes = router.getRoutes().map((r) => [r.path, r.name, r.meta.title, r.meta.requiresAuth])

    expect(routes).toEqual(expect.arrayContaining([
      ['/', 'home', 'Home', true],
      ['/product-types', 'productTypes', 'Tipos de Produto', true],
      ['/products', 'products', 'Produtos', true],
      ['/movements', 'movements', 'Movimentação', true],
      ['/reports', 'reports', 'Relatórios', true],
    ]))
  })

  it('loads every lazy page component', async () => {
    const lazy = router.getRoutes()
      .map((r) => r.components?.default)
      .filter((c): c is () => Promise<{ default: { name: string } }> => typeof c === 'function')

    const names = await Promise.all(lazy.map(async (load) => (await load()).default.name))

    expect(names).toEqual(expect.arrayContaining(['ProductTypesView', 'ProductsView', 'MovementsView', 'ReportsView']))
  })

  it('sends a visitor without tokens to the login page', async () => {
    await go('/products')

    expect(handOff).toHaveBeenCalled()
    expect(authStore.redirectToAuth).toHaveBeenCalledWith('login')
    expect(router.currentRoute.value.query.visit).not.toBe(String(visit))
  })

  it('lets an authenticated user through and sets the page title', async () => {
    localStorage.setItem('accessToken', 'a')
    localStorage.setItem('refreshToken', 'r')
    authStore.isAuthenticated = true

    await go('/reports')

    expect(router.currentRoute.value.name).toBe('reports')
    expect(document.title).toBe('Relatórios - Sistema de Estoque')
    expect(authStore.initializeAuth).not.toHaveBeenCalled()
  })

  it('restores the session from stored tokens before entering', async () => {
    localStorage.setItem('accessToken', 'a')
    localStorage.setItem('refreshToken', 'r')
    authStore.initializeAuth.mockResolvedValue(true)

    await go('/movements')

    expect(authStore.initializeAuth).toHaveBeenCalled()
    expect(router.currentRoute.value.name).toBe('movements')
  })

  it('drops tokens the auth service rejects and sends the user to login', async () => {
    localStorage.setItem('accessToken', 'a')
    localStorage.setItem('refreshToken', 'r')
    localStorage.setItem('vortex_user', '{}')
    authStore.initializeAuth.mockResolvedValue(false)

    await go('/product-types')

    expect(localStorage.getItem('accessToken')).toBeNull()
    expect(localStorage.getItem('refreshToken')).toBeNull()
    expect(localStorage.getItem('vortex_user')).toBeNull()
    expect(authStore.redirectToAuth).toHaveBeenCalledWith('login')
  })

  it('titles an unknown page with the app name', async () => {
    localStorage.setItem('accessToken', 'a')
    localStorage.setItem('refreshToken', 'r')
    authStore.isAuthenticated = true

    await go('/nao-existe')

    expect(document.title).toBe('Vortex - Sistema de Estoque')
  })
})
