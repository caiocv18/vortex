import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { createPinia } from 'pinia'
import { createRouter, createMemoryHistory } from 'vue-router'
import { createVuetify } from 'vuetify'
import App from '@/App.vue'
import { createMemoryStorage } from '@/__tests__/memoryStorage'

// Shell do App.vue: tema, menu do usuário, logout e a restauração da sessão no mount.
// A store de auth é trocada por uma reativa controlada pelo teste (sem rede); a de tema é a real.

interface FakeUser {
  username?: string
  email?: string
}

const auth = await vi.hoisted(async () => {
  const { reactive } = await import('vue')
  return reactive({
    isAuthenticated: false,
    user: null as FakeUser | null,
    logout: vi.fn<() => Promise<void>>(),
    initializeAuth: vi.fn<() => Promise<boolean>>(),
  })
})

vi.mock('@/stores/auth', () => ({ useAuthStore: () => auth }))

const Page = defineComponent({ render: () => h('div', 'página') })

let wrapper: VueWrapper | undefined
const originalWidth = window.innerWidth

function signIn(user: FakeUser | null) {
  auth.isAuthenticated = true
  auth.user = user
}

async function mountApp(width = 1366) {
  Object.defineProperty(window, 'innerWidth', { value: width, configurable: true, writable: true })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['/', '/product-types', '/products', '/movements', '/reports'].map((path) => ({ path, component: Page })),
  })
  await router.push('/')
  await router.isReady()
  wrapper = mount(App, {
    attachTo: document.body,
    global: { plugins: [createPinia(), router, createVuetify()] },
  })
  await flushPromises()
  return wrapper
}

const drawerItem = (title: string) =>
  wrapper!.findAll('.v-navigation-drawer .v-list-item').find((item) => item.text().trim() === title)
const appBarAvatar = () => wrapper!.find('.v-app-bar .v-avatar span').text()
// Último botão do app bar: o de tema
const appBarThemeIcon = () => {
  const buttons = wrapper!.findAll('.v-app-bar > .v-toolbar__content > .v-btn')
  return buttons[buttons.length - 1]!
}

describe('App shell', () => {
  beforeEach(() => {
    vi.stubGlobal('localStorage', createMemoryStorage())
    // O v-menu do usuário posiciona o overlay pelo visualViewport, que o jsdom não tem
    vi.stubGlobal('visualViewport', {
      width: window.innerWidth,
      height: window.innerHeight,
      offsetLeft: 0,
      offsetTop: 0,
      pageLeft: 0,
      pageTop: 0,
      scale: 1,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    })
    // O menu mede o conteúdo por ResizeObserver, que o jsdom também não tem
    vi.stubGlobal(
      'ResizeObserver',
      class {
        observe = vi.fn()
        unobserve = vi.fn()
        disconnect = vi.fn()
      },
    )
    vi.spyOn(console, 'log').mockImplementation(() => {})
    auth.isAuthenticated = false
    auth.user = null
    auth.logout.mockReset().mockResolvedValue(undefined)
    auth.initializeAuth.mockReset()
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    document.body.innerHTML = ''
    Object.defineProperty(window, 'innerWidth', { value: originalWidth, configurable: true, writable: true })
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('shows the stored dark theme and switches it from the drawer and the app bar', async () => {
    localStorage.setItem('theme', 'dark')
    signIn({ username: 'ana', email: 'ana@vortex.dev' })
    await mountApp()

    expect(drawerItem('Tema Escuro')?.find('.mdi-weather-night').exists()).toBe(true)
    expect(appBarThemeIcon().find('.mdi-weather-night').exists()).toBe(true)

    await drawerItem('Tema Escuro')!.trigger('click')
    expect(localStorage.getItem('theme')).toBe('light')
    expect(drawerItem('Tema Claro')?.find('.mdi-weather-sunny').exists()).toBe(true)
    expect(appBarThemeIcon().find('.mdi-weather-sunny').exists()).toBe(true)

    await appBarThemeIcon().trigger('click')
    expect(localStorage.getItem('theme')).toBe('dark')
    expect(drawerItem('Tema Escuro')).toBeDefined()
  })

  it('logs out from the drawer', async () => {
    signIn({ username: 'ana', email: 'ana@vortex.dev' })
    await mountApp()

    await drawerItem('Sair')!.trigger('click')

    expect(auth.logout).toHaveBeenCalledTimes(1)
  })

  it('opens the user menu with the name and e-mail and logs out from it', async () => {
    signIn({ username: 'ana', email: 'ana@vortex.dev' })
    await mountApp()
    expect(appBarAvatar()).toBe('A')

    await wrapper!.find('.v-app-bar .v-btn.mx-2').trigger('click')
    await flushPromises()

    const menu = document.querySelector('.v-overlay__content .v-card')
    expect(menu?.textContent).toContain('ana@vortex.dev')
    expect(menu?.querySelector('.text-title-large')?.textContent).toBe('ana')
    expect(menu?.querySelector('.v-avatar span')?.textContent).toBe('A')

    const logoutButton = [...(menu?.querySelectorAll('button') ?? [])].find((b) => b.textContent?.includes('Sair'))
    logoutButton!.click()
    await flushPromises()
    expect(auth.logout).toHaveBeenCalledTimes(1)
  })

  it('takes the avatar letter from the e-mail when the user has no username', async () => {
    signIn({ email: 'bia@vortex.dev' })
    await mountApp()

    expect(appBarAvatar()).toBe('B')
  })

  it('leaves the avatar empty when the user has neither username nor e-mail', async () => {
    signIn({})
    await mountApp()

    expect(appBarAvatar()).toBe('')
  })

  it('leaves the rail when the drawer itself is clicked (desktop)', async () => {
    signIn({ username: 'ana' })
    await mountApp()
    const drawer = () => wrapper!.find('.v-navigation-drawer')
    const navIcon = () => wrapper!.find('.v-app-bar-nav-icon')
    expect(navIcon().exists()).toBe(false)

    await wrapper!.find('.v-navigation-drawer .v-list-item__append .v-btn').trigger('click')
    expect(drawer().classes()).toContain('v-navigation-drawer--rail')
    expect(navIcon().exists()).toBe(true)

    await drawer().trigger('click')
    expect(drawer().classes()).not.toContain('v-navigation-drawer--rail')
    expect(navIcon().exists()).toBe(false)
  })

  it('restores the session from stored tokens on mount and shows the shell', async () => {
    localStorage.setItem('accessToken', 'access')
    localStorage.setItem('refreshToken', 'refresh')
    auth.initializeAuth.mockImplementation(async () => {
      signIn({ username: 'ana' })
      return true
    })

    await mountApp()

    expect(auth.initializeAuth).toHaveBeenCalledTimes(1)
    expect(wrapper!.find('.v-navigation-drawer').exists()).toBe(true)
    expect(console.log).not.toHaveBeenCalledWith('[App] Auth initialization failed')
  })

  it('keeps the shell hidden when the stored session cannot be restored', async () => {
    localStorage.setItem('accessToken', 'access')
    localStorage.setItem('refreshToken', 'refresh')
    auth.initializeAuth.mockResolvedValue(false)

    await mountApp()

    expect(auth.initializeAuth).toHaveBeenCalledTimes(1)
    expect(wrapper!.find('.v-navigation-drawer').exists()).toBe(false)
    expect(console.log).toHaveBeenCalledWith('[App] Auth initialization failed')
  })

  it('does not try to restore a session with only one of the two tokens', async () => {
    localStorage.setItem('accessToken', 'access')

    await mountApp()

    expect(auth.initializeAuth).not.toHaveBeenCalled()
    expect(wrapper!.find('.v-navigation-drawer').exists()).toBe(false)
  })

  it('does not restore the session again when the user is already signed in', async () => {
    localStorage.setItem('accessToken', 'access')
    localStorage.setItem('refreshToken', 'refresh')
    signIn({ username: 'ana' })

    await mountApp()

    expect(auth.initializeAuth).not.toHaveBeenCalled()
  })
})
