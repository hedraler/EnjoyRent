import { createRouter, createWebHistory } from 'vue-router'
import { hasRole, loadMe, saveTokens, storedTokens } from './api'
import LoginPage from './views/LoginPage.vue'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', redirect: '/overview' },
    { path: '/login', component: LoginPage, meta: { title: '登录' } },
    { path: '/overview', component: () => import('./views/OverviewPage.vue'), meta: { title: '业务概览' } },
    { path: '/accounts', component: () => import('./views/AccountsPage.vue'), meta: { title: '用户与角色' } },
    { path: '/posts', component: () => import('./views/PostsPage.vue'), meta: { title: '社区帖子' } },
    {
      path: '/cooperations',
      component: () => import('./views/CooperationsPage.vue'),
      meta: { title: '推广合作' },
    },
    { path: '/admin', component: () => import('./views/AdminPage.vue'), meta: { title: '审核工作台' } },
    { path: '/bookings', component: () => import('./views/BookingsPage.vue'), meta: { title: '预约与成交' } },
    { path: '/service', component: () => import('./views/SupportPage.vue'), meta: { title: '消息与服务' } },
    { path: '/wallet', component: () => import('./views/WalletPage.vue'), meta: { title: '资金核对' } },
    {
      path: '/contracts',
      component: () => import('./views/ContractsPage.vue'),
      meta: { title: '合同与租金' },
    },
    { path: '/:pathMatch(.*)*', redirect: '/overview' },
  ],
})
router.beforeEach(async (to) => {
  if (to.path === '/login') return
  const login = { path: '/login', query: { redirect: to.fullPath } }
  if (!storedTokens()) return login
  try {
    await loadMe()
    if (!hasRole('ADMIN')) {
      saveTokens(null)
      return { path: '/login', query: { denied: '1' } }
    }
  } catch {
    return login
  }
})
router.afterEach((route) => {
  document.title = String(route.meta.title || '运营工作台') + ' · 享租客管理端'
})
