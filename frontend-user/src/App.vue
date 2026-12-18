<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { hasRole, loadMe, logout, user } from './api'
import DiscoverySidebar from './components/DiscoverySidebar.vue'
import { refreshUnread, unreadWorkspace } from './unread'
import { workspaceOf } from './chat-workspace'
import { ConversationSocket } from './conversations'
import { useAppTheme } from './theme'
useAppTheme()
const router = useRouter()
const route = useRoute()
const isDiscovery = computed(() => route.path === '/' || route.path === '/find')
const isNotifications = computed(() => route.path === '/notifications')
const isMessages = computed(() => route.path.endsWith('/messages'))
const isUnitDetail = computed(() => route.name === 'unit-detail')
const isAssistant = computed(() => route.name === 'rent-assistant')
const isOrders = computed(() => route.path === '/orders')
const viewKey = computed(() => {
  if (isOrders.value) return route.path
  if (route.path === '/service') return `/service:${route.query.tab ?? 'notifications'}`
  return route.fullPath
})
const workspace = computed(() =>
  route.meta.creatorWorkspace ? 'creator' : route.meta.ownerWorkspace ? 'owner' : '',
)
const authorized = computed(() => {
  if (!route.meta.login && !route.meta.role) return true
  return !!user.value && (typeof route.meta.role !== 'string' || hasRole(route.meta.role))
})
// 首次导航完成前工作区仍未知。登录页拿到身份后也要等目标路由确认再订阅。
const inboxReady = computed(() => route.matched.length > 0 && route.path !== '/login' && authorized.value)
watch(
  [inboxReady, () => route.fullPath, () => user.value?.id],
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
watch(authorized, (allowed) => {
  if (allowed || busy.value) return
  if (!user.value) void router.replace({ path: '/login', query: { redirect: route.fullPath } })
  else void router.replace(route.meta.role === 'OWNER' ? '/owner-application' : '/creator-application')
})
onMounted(async () => {
  await router.isReady()
  if (route.meta.login || route.meta.role) return
  loadMe().catch(() => {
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
  <DiscoverySidebar v-if="!workspace && !isUnitDetail && !isAssistant" :busy="busy" @leave="leave" />
  <div v-if="error" role="alert" class="alert global-alert discovery-alert">
    {{ error }} <button class="text-button" @click="error = ''">关闭</button>
  </div>
  <RouterView v-if="isAssistant && authorized" :key="`assistant:${user?.id}`" />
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
