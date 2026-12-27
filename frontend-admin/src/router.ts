import { createRouter, createWebHistory } from 'vue-router'
import { ApiError, hasRole, loadMe, syncLoginVersion, saveTokens, storedTokens } from './api'
import { preparePageReads } from './page-reads'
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
let verifiedSession: string | undefined
function session() {
  const tokens = storedTokens()
  return tokens ? tokens.user.id + ':' + tokens.refreshToken.split('.', 1)[0] : undefined
}
let cancelReads: (() => void) | undefined
router.beforeEach(async (to) => {
  cancelReads?.()
  cancelReads = undefined
  if (to.path === '/login') {
    verifiedSession = undefined
    return
  }
  const login = { path: '/login', query: { redirect: to.fullPath } }
  const current = session()
  if (!current) return login
  to.meta.loginVersion = syncLoginVersion()
  const stop = current === verifiedSession && hasRole('ADMIN') ? preparePageReads(to) : undefined
  cancelReads = stop
  try {
    await loadMe()
    if (to.meta.loginVersion !== syncLoginVersion()) {
      stop?.()
      return
    }
    if (!hasRole('ADMIN')) {
      stop?.()
      verifiedSession = undefined
      saveTokens(null)
      return { path: '/login', query: { denied: '1' } }
    }
    verifiedSession = current
  } catch (error) {
    stop?.()
    verifiedSession = undefined
    if (to.meta.loginVersion !== syncLoginVersion()) return
    if (!storedTokens() || (error instanceof ApiError && error.status === 401)) return login
    to.meta.identityIssue = error instanceof ApiError && error.status === 403 ? 'denied' : 'unavailable'
  }
})
router.afterEach((route, _, failure) => {
  if (failure) return
  document.title = String(route.meta.title || '运营工作台') + ' · 享租客管理端'
})

// 初次进入时 App 尚无已匹配的路由。只让仍生效的导航在挂载前重新走身份核验。
router.beforeResolve(to => {
  if (to.meta.loginVersion !== undefined && to.meta.loginVersion !== syncLoginVersion())
    return { path: to.path, query: to.query, hash: to.hash, force: true }
})
