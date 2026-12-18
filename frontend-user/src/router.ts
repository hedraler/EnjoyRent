import { createRouter, createWebHistory } from 'vue-router'
import { hasRole, loadMe, storedTokens } from './api'
import FeedPage from './views/FeedPage.vue'

// 次要页面按需加载，进入首页不提前下载订单、工作台和编辑器。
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
    { path: '/reports', component: () => import('./views/ReportsPage.vue'), meta: { login: true } },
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
router.beforeEach(async (to) => {
  if (to.path === '/bookings' && to.query.id && to.query.tab !== 'rewards')
    return { path:'/orders', query:{ ...to.query, kind:to.query.tab === 'intents' ? 'intents' : 'bookings' }, replace:true }
  if (to.path === '/contracts' && (to.query.id || to.query.bill) && !to.query.bookingId)
    return { path:'/orders', query:{ ...to.query, kind:'leases' }, replace:true }
  if (to.path === '/service' && to.query.tab === 'conversations') {
    const { tab, ...query } = to.query
    return { path: '/messages', query, replace: true }
  }
  if (to.path === '/service' && to.query.tab === 'profile') return { path: '/me/profile', replace: true }
  if (to.path === '/service' && to.query.tab === 'cases') return { path: '/service', replace: true }
  if (to.meta.login || to.meta.role) {
    if (!storedTokens()) return { path: '/login', query: { redirect: to.fullPath } }
    try {
      await loadMe()
    } catch {
      return { path: '/login', query: { redirect: to.fullPath } }
    }
    if (to.path === '/creator-application' && hasRole('CREATOR'))
      return { path: '/creator/cooperations', replace: true }
    if (typeof to.meta.role === 'string' && !hasRole(to.meta.role))
      return { path: to.meta.role === 'OWNER' ? '/owner-application' : '/creator-application' }
    if (to.path === '/creator/cooperations' && to.query.unitId)
      return { path: '/creator/discover', query: { unitId: to.query.unitId }, replace: true }
  }
})
