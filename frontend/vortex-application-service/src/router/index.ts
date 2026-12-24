import { createRouter, createWebHistory, type RouteComponent, type RouteRecordRaw } from 'vue-router'
import HomeView from '../views/HomeView.vue'
import { useAuthStore } from '@/stores/auth'
import { awaitAuthHandOff } from '@/utils/authCallback'

// Tipa o meta das rotas: sem isso to.meta.title é unknown e o template do título viraria "[object Object]"
declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    requiresAuth?: boolean
  }
}

// Every page needs a signed-in user; only the path, the name, the title and the view change
function protectedRoute(path: string, name: string, title: string, component: RouteComponent | (() => Promise<RouteComponent>)): RouteRecordRaw {
  return { path, name, component, meta: { title, requiresAuth: true } }
}

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    protectedRoute('/', 'home', 'Home', HomeView),
    protectedRoute('/product-types', 'productTypes', 'Tipos de Produto', () => import('../views/ProductTypesView.vue')),
    protectedRoute('/products', 'products', 'Produtos', () => import('../views/ProductsView.vue')),
    protectedRoute('/movements', 'movements', 'Movimentação', () => import('../views/MovementsView.vue')),
    protectedRoute('/reports', 'reports', 'Relatórios', () => import('../views/ReportsView.vue')),
  ]
})

// Route guard for authentication
// Guard por valor de retorno (false cancela, true segue), sem o callback next(),
// que misturado com return false gerava o aviso "next() was never called".
router.beforeEach(async (to, from) => {
  const authStore = useAuthStore()
  
  console.log('[Router] Navigation to:', to.path)
  console.log('[Router] From:', from.path)

  // Check if route requires authentication
  const requiresAuth = to.meta.requiresAuth !== false
  
  if (requiresAuth) {
    // A sessão que voltou do login só chega ao localStorage depois da troca no serviço
    // (utils/authCallback.ts); sem hand-off nesta carga de página, resolve na hora.
    await awaitAuthHandOff()

    // First, check if we have stored tokens
    const hasAccessToken = localStorage.getItem('accessToken')
    const hasRefreshToken = localStorage.getItem('refreshToken')
    console.log('[Router] Has access token:', !!hasAccessToken)
    console.log('[Router] Has refresh token:', !!hasRefreshToken)
    console.log('[Router] Is authenticated:', authStore.isAuthenticated)
    
    if (hasAccessToken && hasRefreshToken) {
      // Try to initialize auth store if not already authenticated
      if (!authStore.isAuthenticated) {
        console.log('[Router] Initializing auth...')
        const initialized = await authStore.initializeAuth()
        console.log('[Router] Auth initialized:', initialized)
        if (!initialized) {
          // Clear the bad tokens
          localStorage.removeItem('accessToken')
          localStorage.removeItem('refreshToken')
          localStorage.removeItem('vortex_user')
          
          // Tokens are invalid, redirect to auth
          console.log('[Router] Tokens invalid, redirecting to login')
          authStore.redirectToAuth('login')
          return false
        }
      }
    } else {
      // No tokens, redirect to auth
      console.log('[Router] No tokens found, redirecting to login')
      authStore.redirectToAuth('login')
      return false
    }
  }

  return true
})

// Só depois de a navegação valer: o voltar do navegador com um diálogo aberto fecha o diálogo e cancela a navegação, e o
// título ficaria o da página em que não se entrou
router.afterEach((to, _from, failure) => {
  if (!failure) document.title = `${to.meta.title || 'Vortex'} - Sistema de Estoque`
})

export default router
