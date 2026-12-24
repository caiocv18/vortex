import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const authStore = vi.hoisted(() => ({
  isAuthenticated: false,
  initializeAuth: vi.fn(),
  redirectToAuth: vi.fn(),
}))
const handOff = vi.hoisted(() => vi.fn())

vi.mock('@/stores/auth', () => ({ useAuthStore: () => authStore }))
vi.mock('@/utils/authCallback', () => ({ awaitAuthHandOff: handOff }))
vi.mock('../../views/HomeView.vue', () => ({ default: { name: 'HomeView', render: () => null } }))

const { default: router } = await import('@/router')

// O guard só pula a sessão quando a rota diz requiresAuth: false; nenhuma rota do app faz isso
// hoje, mas uma página pública registrada depois (addRoute) entra sem token nem redirecionamento.
describe('router guard on a public route', () => {
  beforeEach(() => {
    handOff.mockReset().mockResolvedValue(false)
    authStore.redirectToAuth.mockReset()
    localStorage.clear()
    vi.spyOn(console, 'log').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  // O v-dialog aberto cancela assim o voltar do navegador
  it('keeps the title of the page when the navigation is cancelled', async () => {
    const open = (name: string) =>
      router.addRoute({ path: `/${name}`, name, component: { render: () => null }, meta: { title: name, requiresAuth: false } })
    open('fica')
    open('cancelada')
    await router.push('/fica')
    const release = router.beforeEach(() => false)

    await router.push('/cancelada')
    release()

    expect(router.currentRoute.value.name).toBe('fica')
    expect(document.title).toBe('fica - Sistema de Estoque')
  })

  it('lets a visitor without tokens into a route that does not require auth', async () => {
    router.addRoute({
      path: '/publica',
      name: 'publica',
      component: { render: () => null },
      meta: { title: 'Pública', requiresAuth: false },
    })

    await router.push('/publica')

    expect(router.currentRoute.value.name).toBe('publica')
    expect(document.title).toBe('Pública - Sistema de Estoque')
    expect(handOff).not.toHaveBeenCalled()
    expect(authStore.redirectToAuth).not.toHaveBeenCalled()
  })
})
