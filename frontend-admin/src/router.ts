import { createRouter, createWebHistory } from 'vue-router'
import { hasRole, loadMe, storedTokens } from './api'
import AdminPage from './views/AdminPage.vue'
import BookingsPage from './views/BookingsPage.vue'
import SupportPage from './views/SupportPage.vue'
import WalletPage from './views/WalletPage.vue'
import ContractsPage from './views/ContractsPage.vue'
import LoginPage from './views/LoginPage.vue'
export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/admin' },
    { path: '/login', component: LoginPage },
    { path: '/admin', component: AdminPage },
    { path: '/bookings', component: BookingsPage },
    { path: '/service', component: SupportPage },
    { path: '/wallet', component: WalletPage },
    { path: '/contracts', component: ContractsPage },
    { path: '/:pathMatch(.*)*', redirect: '/admin' },
  ],
})
router.beforeEach(async (to) => {
  if (to.path === '/login') return
  if (!storedTokens()) return { path: '/login', query: { redirect: to.fullPath } }
  try {
    await loadMe()
    if (!hasRole('ADMIN')) return { path: '/login', query: { denied: '1' } }
  } catch {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
})
