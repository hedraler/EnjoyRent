<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { hasRole, loadMe, loginVersion, logout, user } from './api'
import DiscoverySidebar from './components/DiscoverySidebar.vue'
import { refreshUnread, unreadWorkspace } from './unread'
import { workspaceOf } from './chat-workspace'
import { ConversationSocket } from './conversations'
import { useAppTheme } from './theme'
useAppTheme()
const router = useRouter()
const route = useRoute()
const checking = ref(false)
async function recheckIdentity() {
  if (checking.value) return
  checking.value = true
  try {
    await router.replace({ path: route.path, query: route.query, hash: route.hash, force: true })
  } finally {
    checking.value = false
  }
}
const isDiscovery = computed(() => route.path === '/' || route.path === '/find')
const isNotifications = computed(() => route.path === '/notifications')
const isMessages = computed(() => route.path.endsWith('/messages'))
const isUnitDetail = computed(() => route.name === 'unit-detail')
const isAssistant = computed(() => route.name === 'rent-assistant')
const isOrders = computed(() => route.path === '/orders')
const viewKey = computed(() => {
  if (route.path === '/find') return '/find:' + (route.query.homePost ?? '')
  if (isOrders.value || ['/me/transactions', '/favorites', '/me/coupons'].includes(route.path)) return route.path
  if (route.path === '/service') return `/service:${route.query.tab ?? 'notifications'}`
  return route.fullPath
})
const workspace = computed(() =>
  route.meta.creatorWorkspace ? 'creator' : route.meta.ownerWorkspace ? 'owner' : '',
)
const authorized = computed(() => {
  if (!route.meta.login && !route.meta.role) return true
  return route.meta.loginVersion === loginVersion.value && !!user.value && (typeof route.meta.role !== 'string' || hasRole(route.meta.role))
})
// 首次导航完成前工作区仍未知。登录页拿到身份后也要等目标路由确认再订阅。
const inboxReady = computed(() => route.matched.length > 0 && !route.meta.identityIssue && route.path !== '/login' && authorized.value)
watch(
  [inboxReady, () => route.path === '/find' ? route.path : route.fullPath, () => user.value?.id],
  () => {
    if (!inboxReady.value && user.value) return
    unreadWorkspace(workspaceOf(route))
    void refreshUnread()
  },
  { immediate: true },
)
watch(
  [inboxReady, () => user.value?.id, () => workspaceOf(route), isMessages],
  (_, __, cleanup) => {
    if (!inboxReady.value || !user.value || isMessages.value) return
    const socket = new ConversationSocket(
      {
        state: () => {},
        ready: () => {
          void refreshUnread()
          window.dispatchEvent(new Event('business-inbox-updated'))
        },
        error: () => {},
        event: (event) => {
          void refreshUnread()
          if (event.type === 'INBOX_UPDATED' || event.type === 'SYNC_REQUIRED')
            window.dispatchEvent(new Event('business-inbox-updated'))
        },
      },
      workspaceOf(route),
    )
    socket.start()
    cleanup(() => socket.stop())
  },
  { immediate: true },
)
const error = ref('')
const busy = ref(false)
// 另一个标签页退出、切换账号或刷新后角色变化时，先卸载私有页面再跳转。
watch([authorized, loginVersion], ([allowed]) => {
  if (!route.meta.login && !route.meta.role) return
  if (!user.value) {
    if (!busy.value) void router.replace({ path: '/login', query: { redirect: route.fullPath } })
  } else if (route.meta.loginVersion !== loginVersion.value) {
    void router.replace({ path: route.path, query: route.query, hash: route.hash, force: true })
  } else if (!allowed && !route.meta.identityIssue) {
    void router.replace(route.meta.role === 'OWNER' ? '/owner-application' : '/creator-application')
  }
}, { flush: 'post' })
onMounted(async () => {
  await router.isReady()
  if (route.meta.login || route.meta.role) return
  const version = loginVersion.value
  loadMe().catch(() => {
    if (loginVersion.value !== version) return
    error.value = '暂时无法确认登录状态，请稍后重试。'
  })
})
async function leave() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await logout()
    await router.replace('/')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <main v-if="route.meta.identityIssue" id="main" class="container page empty-state">
    <h1>验证登录状态</h1>
    <p role="alert">{{ route.meta.identityIssue === 'denied'
      ? '当前账号没有权限访问此页面。' : '暂时无法确认登录状态，请检查网络或稍后重试。' }}</p>
    <button type="button" class="secondary" :disabled="checking" @click="recheckIdentity">
      {{ checking ? '正在验证…' : '重新验证' }}
    </button>
    <RouterLink class="text-button" to="/">返回首页</RouterLink>
  </main>
  <!-- 首次解析路由时先等待目标，避免在登录页和工作台短暂显示租客侧栏。 -->
  <template v-else-if="route.matched.length">
    <DiscoverySidebar v-if="route.path !== '/login' && !workspace && !isUnitDetail && !isAssistant" :busy="busy" @leave="leave" />
    <div v-if="error" role="alert" class="alert global-alert discovery-alert">
      {{ error }} <button class="text-button" @click="error = ''">关闭</button>
    </div>
    <main v-if="route.path === '/login'" id="main"><RouterView /></main>
    <RouterView v-else-if="isAssistant && authorized" :key="`assistant:${user?.id}`" />
    <RouterView v-else-if="workspace && authorized" :key="`${workspace}:${user?.id ?? 'anonymous'}`" />
    <div v-else-if="authorized" class="workspace-shell" :class="{ 'unit-shell': isUnitDetail }">
      <main
        id="main"
        class="workspace-main"
        :class="{ 'discovery-main': isDiscovery, 'is-feed': isDiscovery || isNotifications || isMessages }"
      >
        <RouterView :key="`${viewKey}:${user?.id ?? 'anonymous'}`" />
      </main>
    </div>
  </template>
  <main v-else id="main" aria-busy="true" aria-label="正在加载页面"></main>
</template>
