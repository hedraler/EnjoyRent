import { createRouter, createWebHistory } from 'vue-router'
import { ApiError, hasRole, loadMe, syncLoginVersion, storedTokens } from './api'

// 页面按路由引入自己的组件和样式，登录入口无需预载社区、编辑器和工作台。
const FeedPage = () => import('./views/FeedPage.vue')
const PropertyPage = () => import('./views/PropertyPage.vue')
const AuthPage = () => import('./views/AuthPage.vue')
const OwnerPage = () => import('./views/OwnerPage.vue')
const PropertiesPage = () => import('./views/PropertiesPage.vue')
const NotFoundPage = () => import('./views/NotFoundPage.vue')
const WalletPage = () => import('./views/WalletPage.vue')
const BookingsPage = () => import('./views/BookingsPage.vue')
const SupportPage = () => import('./views/SupportPage.vue')
const ContractsPage = () => import('./views/ContractsPage.vue')
const NotificationsPage = () => import('./views/NotificationsPage.vue')
const MessagesPage = () => import('./views/MessagesPage.vue')
const PostPage = () => import('./views/PostPage.vue')
const ProfilePage = () => import('./views/ProfilePage.vue')
const FavoritesPage = () => import('./views/FavoritesPage.vue')
const WorkspacePage = () => import('./views/WorkspacePage.vue')
const CreatorPosts = () => import('./views/CreatorPosts.vue')
const OrdersPage = () => import('./views/OrdersPage.vue')
const CreatorEnrollmentPage = () => import('./views/CreatorEnrollmentPage.vue')
const PublicProfilePage = () => import('./views/PublicProfilePage.vue')
const CreatorWorkspace = () => import('./views/CreatorWorkspace.vue')
const CreatorOverviewPage = () => import('./views/CreatorOverviewPage.vue')
const CreatorPublishPage = () => import('./views/CreatorPublishPage.vue')
const CreatorCooperationsPage = () => import('./views/CreatorCooperationsPage.vue')
const CreatorRewardsPage = () => import('./views/CreatorRewardsPage.vue')
const CreatorWalletPage = () => import('./views/CreatorWalletPage.vue')
const CreatorDiscoveryPage = () => import('./views/CreatorDiscoveryPage.vue')

const PropertyEditor = () => import('./views/PropertyEditor.vue')

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', component: FeedPage },
    { path: '/find', component: () => import('./views/BrowsePage.vue') },
    { path: '/agent', name: 'rent-assistant', component: () => import('./views/AgentPage.vue'), meta: { login: true } },
    {
      path: '/posts/new',
      name: 'post-compose',
      component: () => import('./views/PostEditor.vue'),
      meta: { login: true },
    },
    { path: '/posts/:id', component: PostPage },
    { path: '/users/:id', component: PublicProfilePage },
    { path: '/me', component: ProfilePage, meta: { login: true } },
    { path: '/me/profile', component: () => import('./views/PersonalProfilePage.vue'), meta: { login: true } },
    { path: '/me/settings', redirect: '/me/profile' },
    { path: '/me/transactions', component: () => import('./views/TransactionsPage.vue'), meta: { login: true } },
    { path: '/favorites', component: FavoritesPage, meta: { login: true } },
    { path: '/orders', component: OrdersPage, meta: { login: true } },
    { path: '/me/coupons', component: () => import('./views/MyCouponsPage.vue'), meta: { login: true } },
    { path: '/creator-application', component: CreatorEnrollmentPage, meta: { login: true } },
    {
      path: '/creator',
      component: CreatorWorkspace,
      meta: { role: 'CREATOR', creatorWorkspace: true },
      children: [
        { path: '', component: CreatorOverviewPage },
        { path: 'messages', component: MessagesPage },
        { path: 'users/:id', component: PublicProfilePage },
        { path: 'posts/:id', component: PostPage },
        { path: 'posts', component: CreatorPosts },
        { path: 'publish', component: CreatorPublishPage },
        { path: 'cooperations', component: CreatorCooperationsPage },
        { path: 'discover', component: CreatorDiscoveryPage },
        {
          path: 'rewards',
          component: CreatorRewardsPage,
          meta: { role: 'CREATOR' },
        },
        { path: 'wallet', component: CreatorWalletPage, meta: { role: 'CREATOR' } },
      ],
    },
    {
      path: '/owner',
      component: WorkspacePage,
      meta: { role: 'OWNER', ownerWorkspace: true },
      children: [
        { path: '', component: () => import('./views/OwnerOverviewPage.vue') },
        { path: 'messages', component: MessagesPage },
        { path: 'users/:id', component: PublicProfilePage },
        { path: 'posts/:id', component: PostPage },
        { path: 'properties', component: PropertiesPage },
        { path: 'properties/new', component: PropertyEditor },
        { path: 'properties/:id/edit', component: PropertyEditor },
        { path: 'bookings', component: () => import('./views/OwnerBookingsPage.vue') },
        { path: 'contracts', component: ContractsPage, props: { perspective: 'owner' } },
        { path: 'coupons', component: () => import('./views/OwnerCouponsPage.vue') },
        { path: 'cooperations', component: () => import('./views/OwnerCooperationsPage.vue') },
        { path: 'wallet', component: WalletPage },
      ],
    },
    { path: '/homes/:id', name: 'unit-detail', component: PropertyPage },
    { path: '/login', component: AuthPage },
    { path: '/owner-application', component: OwnerPage, meta: { login: true } },
    { path: '/wallet', component: WalletPage, meta: { login: true } },
    { path: '/reports', redirect: to => ({ path: '/me/cases', query: to.query }) },
    { path: '/me/cases', component: () => import('./views/ReportsPage.vue'), meta: { login: true } },
    {
      path: '/community',
      redirect: (to) => (to.query.tab === 'cooperations' ? '/creator/cooperations' : '/'),
    },
    { path: '/bookings', component: BookingsPage, meta: { login: true } },
    { path: '/contracts', component: ContractsPage, meta: { login: true } },
    { path: '/service', component: SupportPage, meta: { login: true } },
    {
      path: '/service/notices/:noticeId(\\d+)/:kind(booking|contract|bill|intent)/:recordId(\\d+)',
      component: () => import('./views/NoticeRecordPage.vue'),
      meta: { login: true },
    },
    { path: '/notifications', component: NotificationsPage, meta: { login: true } },
    { path: '/messages', component: MessagesPage, meta: { login: true } },
    { path: '/my-properties', redirect: '/owner/properties' },
    { path: '/my-properties/new', redirect: '/owner/properties/new' },
    { path: '/my-properties/:id/edit', redirect: (to) => `/owner/properties/${to.params.id}/edit` },
    { path: '/admin/:pathMatch(.*)*', component: NotFoundPage },
    { path: '/:pathMatch(.*)*', component: NotFoundPage },
  ],
})
// 标签页只用固定的页面名称，不包含用户输入、聊天内容或搜索参数。
const titles: Record<string, string> = {
  '/': '首页', '/login': '登录', '/find': '找房', '/agent': 'AI 找房', '/homes/:id': '房源详情',
  '/posts/new': '发布帖子', '/posts/:id': '帖子详情', '/users/:id': '用户主页',
  '/me': '个人中心', '/me/profile': '个人资料', '/me/transactions': '我的流水',
  '/me/coupons': '我的优惠券', '/me/cases': '投诉回执', '/favorites': '我的收藏',
  '/orders': '我的订单', '/messages': '消息', '/notifications': '通知', '/service': '服务中心',
  '/owner': '房东工作台', '/owner/properties': '我的房源', '/owner/properties/new': '新增房源',
  '/owner/properties/:id/edit': '编辑房源', '/creator': '创作者工作台', '/creator/posts': '我的帖子',
  '/creator/publish': '发布推广帖', '/creator/discover': '发现房源',
}
router.afterEach((to, _, failure) => {
  if (failure) return
  const title = titles[to.matched.at(-1)?.path ?? ''] ||
    (to.meta.ownerWorkspace ? '房东工作台' : to.meta.creatorWorkspace ? '创作者工作台' : '')
  document.title = title ? title + ' · 享租客' : '享租客 · 好房，直接相遇'
})
router.beforeEach(async (to) => {
  if (to.path === '/bookings' && to.query.id && to.query.tab !== 'rewards')
    return { path:'/orders', query:{ ...to.query, kind:to.query.tab === 'intents' ? 'intents' : 'bookings' }, replace:true }
  if (to.path === '/contracts' && (to.query.id || to.query.bill) && !to.query.bookingId)
    return { path:'/orders', query:{ ...to.query, kind:'leases' }, replace:true }
  if (to.path === '/service' && to.query.tab === 'conversations') {
    const { tab, ...query } = to.query
    return { path: '/messages', query, replace: true }
  }
  if (to.path === '/service' && to.query.tab === 'deposits')
    return { path: '/me/transactions', query: { origin: 'DEPOSIT', page: to.query.page }, replace: true }
  if (to.path === '/service' && to.query.tab === 'favorites')
    return { path: '/favorites', query: { tab: to.query.kind === 'properties' ? 'properties' : 'posts', page: to.query.page }, replace: true }
  if (to.path === '/service' && to.query.tab === 'profile') return { path: '/me/profile', replace: true }
  if (to.path === '/service' && to.query.tab === 'cases') return { path: '/me/cases', query: { id: to.query.id }, replace: true }
  if (to.meta.login || to.meta.role) {
    if (!storedTokens()) return { path: '/login', query: { redirect: to.fullPath } }
    to.meta.loginVersion = syncLoginVersion()
    try {
      await loadMe()
      if (to.meta.loginVersion !== syncLoginVersion()) return
    } catch (error) {
      if (to.meta.loginVersion !== syncLoginVersion()) return
      if (!storedTokens() || (error instanceof ApiError && error.status === 401))
        return { path: '/login', query: { redirect: to.fullPath } }
      to.meta.identityIssue = error instanceof ApiError && error.status === 403 ? 'denied' : 'unavailable'
      return
    }
    if (to.path === '/me/cases' && !to.query.id && /^[1-9]\d*$/.test(String(to.query.subjectId || ''))) {
      const id = String(to.query.subjectId)
      const subject = to.query.subjectType
      if (subject === 'POST') return { path: '/posts/' + id, replace: true }
      if (subject === 'PROPERTY') return { path: '/homes/' + id, query: { unitId: to.query.unitId }, replace: true }
      if (subject === 'BOOKING' || subject === 'INTENT') {
        const kind = subject === 'INTENT' ? 'intents' : 'bookings'
        if (hasRole('OWNER') && !hasRole('TENANT')) return { path: '/owner/bookings', query: { tab: kind, id }, replace: true }
        return { path: '/orders', query: { kind, id }, replace: true }
      }
      if (subject === 'REWARD' && hasRole('CREATOR')) return { path: '/creator/rewards', query: { rewardId: id }, replace: true }
      if (subject === 'REWARD' && hasRole('OWNER')) return { path: '/owner/bookings', query: { tab: 'rewards', id }, replace: true }
    }
    if (to.path === '/creator-application' && hasRole('CREATOR'))
      return { path: '/creator/cooperations', replace: true }
    if (typeof to.meta.role === 'string' && !hasRole(to.meta.role))
      return { path: to.meta.role === 'OWNER' ? '/owner-application' : '/creator-application' }
    if (to.path === '/creator/cooperations' && to.query.unitId)
      return { path: '/creator/discover', query: { unitId: to.query.unitId }, replace: true }
  }
})

// 初次进入时 App 尚无已匹配的路由。只让仍生效的导航在挂载前重新走身份核验。
router.beforeResolve(to => {
  if (to.meta.loginVersion !== undefined && to.meta.loginVersion !== syncLoginVersion())
    return { path: to.path, query: to.query, hash: to.hash, force: true }
})
