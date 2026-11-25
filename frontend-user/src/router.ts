import { createRouter, createWebHistory } from 'vue-router'
import { hasRole, loadMe, storedTokens } from './api'
import BrowsePage from './views/BrowsePage.vue'
import PropertyPage from './views/PropertyPage.vue'
import AuthPage from './views/AuthPage.vue'
import OwnerPage from './views/OwnerPage.vue'
import PropertiesPage from './views/PropertiesPage.vue'
import PropertyEditor from './views/PropertyEditor.vue'
import NotFoundPage from './views/NotFoundPage.vue'
import WalletPage from './views/WalletPage.vue'
import CommunityPage from './views/CommunityPage.vue'
import BookingsPage from './views/BookingsPage.vue'
import SupportPage from './views/SupportPage.vue'
import ContractsPage from './views/ContractsPage.vue'
import NotificationsPage from './views/NotificationsPage.vue'
import MessagesPage from './views/MessagesPage.vue'
import FeedPage from './views/FeedPage.vue'
import PostEditor from './views/PostEditor.vue'
import PostPage from './views/PostPage.vue'
import ProfilePage from './views/ProfilePage.vue'
import FavoritesPage from './views/FavoritesPage.vue'
import WorkspacePage from './views/WorkspacePage.vue'
import CreatorPosts from './views/CreatorPosts.vue'
import OrdersPage from './views/OrdersPage.vue'
import CreatorEnrollmentPage from './views/CreatorEnrollmentPage.vue'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', component: FeedPage },
    { path: '/find', component: BrowsePage },
    { path: '/posts/new', component: PostEditor, meta: { login: true } },
    { path: '/posts/:id', component: PostPage },
    { path: '/me', component: ProfilePage, meta: { login: true } },
    { path: '/me/settings', component: SupportPage, meta: { login: true }, props: { initialTab: 'profile' } },
    { path: '/favorites', component: FavoritesPage, meta: { login: true } },
    { path: '/orders', component: OrdersPage, meta: { login: true } },
    { path: '/creator-application', component: CreatorEnrollmentPage, meta: { login: true } },
    {
      path: '/creator',
      component: WorkspacePage,
      meta: { role: 'CREATOR' },
      children: [
        { path: '', component: CreatorPosts },
        { path: 'cooperations', component: CommunityPage },
        {
          path: 'rewards',
          component: BookingsPage,
          props: { perspective: 'creator', initialTab: 'rewards' },
          meta: { role: 'CREATOR' },
        },
        { path: 'wallet', component: WalletPage, meta: { role: 'CREATOR' } },
      ],
    },
    {
      path: '/owner',
      component: WorkspacePage,
      meta: { role: 'OWNER' },
      children: [
        { path: '', redirect: '/owner/properties' },
        { path: 'properties', component: PropertiesPage },
        { path: 'properties/new', component: PropertyEditor },
        { path: 'properties/:id/edit', component: PropertyEditor },
        { path: 'bookings', component: BookingsPage, props: { perspective: 'owner' } },
        { path: 'contracts', component: ContractsPage, props: { perspective: 'owner' } },
        { path: 'cooperations', component: CommunityPage },
        { path: 'wallet', component: WalletPage },
      ],
    },
    { path: '/homes/:id', component: PropertyPage },
    { path: '/login', component: AuthPage },
    { path: '/owner-application', component: OwnerPage, meta: { login: true } },
    { path: '/wallet', component: WalletPage, meta: { login: true } },
    {
      path: '/community',
      redirect: (to) => (to.query.tab === 'cooperations' ? '/creator/cooperations' : '/'),
    },
    { path: '/bookings', component: BookingsPage, meta: { login: true } },
    { path: '/contracts', component: ContractsPage, meta: { login: true } },
    { path: '/service', component: SupportPage, meta: { login: true } },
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
  if (to.path === '/service' && to.query.tab === 'conversations') return { path: '/messages', replace: true }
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
  }
})
