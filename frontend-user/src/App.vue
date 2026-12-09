<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loadMe, logout, user } from './api'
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
const isOrders = computed(() => route.path === '/orders')
const viewKey = computed(() => {
  if (isOrders.value) return route.path
  if (route.path === '/service') return `/service:${route.query.tab ?? 'notifications'}`
  return route.fullPath
})
const workspace = computed(() =>
  route.meta.creatorWorkspace ? 'creator' : route.meta.ownerWorkspace ? 'owner' : '',
)
watch(
  () => [route.fullPath, user.value?.id],
  () => {
    unreadWorkspace(workspaceOf(route))
    void refreshUnread()
  },
  { immediate: true },
)
watch(
  [() => user.value?.id, () => workspaceOf(route), isMessages],
  (_, __, cleanup) => {
    if (!user.value || isMessages.value) return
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
onMounted(() => {
  loadMe().catch(() => {
    error.value = '暂时无法确认登录状态，请稍后重试。'
  })
})
async function leave() {
  busy.value = true
  error.value = ''
  try {
    await logout()
    await router.push('/')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <DiscoverySidebar v-if="!workspace && !isUnitDetail" :busy="busy" @leave="leave" />
  <div v-if="error" role="alert" class="alert global-alert discovery-alert">
    {{ error }} <button class="text-button" @click="error = ''">关闭</button>
  </div>
  <RouterView v-if="workspace" :key="`${workspace}:${user?.id ?? 'anonymous'}`" />
  <div v-else class="workspace-shell" :class="{ 'unit-shell': isUnitDetail }">
    <main
      id="main"
      class="workspace-main"
      :class="{ 'discovery-main': isDiscovery, 'is-feed': isDiscovery || isNotifications || isMessages }"
    >
      <RouterView :key="`${viewKey}:${user?.id ?? 'anonymous'}`" />
    </main>
  </div>
</template>
