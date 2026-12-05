<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loadMe, logout, user } from './api'
import DiscoverySidebar from './components/DiscoverySidebar.vue'
import { refreshUnread, unreadWorkspace } from './unread'
import { workspaceOf } from './chat-workspace'
import { ConversationSocket } from './conversations'
import DiscoverySearch from './components/DiscoverySearch.vue'
import { useAppTheme } from './theme'
useAppTheme()
const router = useRouter()
const route = useRoute()
const isDiscovery = computed(() => route.path === '/' || route.path === '/find')
const isNotifications = computed(() => route.path === '/notifications')
const isMessages = computed(() => route.path.endsWith('/messages'))
const isPostEditor = computed(() => route.name === 'post-compose')
const isOwnerApplication = computed(() => route.path === '/owner-application')
const isCreatorApplication = computed(() => route.path === '/creator-application')
const isUnitDetail = computed(() => route.name === 'unit-detail')
const isOrders = computed(() => route.path === '/orders')
const compactSidebar = computed(
  () =>
    isPostEditor.value ||
    route.path === '/find' ||
    isOwnerApplication.value ||
    isCreatorApplication.value ||
    isOrders.value,
)
const viewKey = computed(() => {
  if (isOrders.value) return route.path
  if (route.path === '/service') return `/service:${route.query.tab ?? 'notifications'}`
  return route.fullPath
})
const workspace = computed(() =>
  route.meta.creatorWorkspace ? 'creator' : route.meta.ownerWorkspace ? 'owner' : '',
)
const searchForm = ref({ city: '', q: '' })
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
        },
        error: () => {},
        event: () => {
          void refreshUnread()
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
  <DiscoverySidebar
    v-if="!workspace && !isUnitDetail"
    :class="{ 'orders-sidebar': isOrders }"
    :busy="busy"
    :compact="compactSidebar"
    @leave="leave"
  />
  <div v-if="error" role="alert" class="alert global-alert discovery-alert">
    {{ error }} <button class="text-button" @click="error = ''">关闭</button>
  </div>
  <RouterView v-if="workspace" :key="`${workspace}:${user?.id ?? 'anonymous'}`" />
  <div
    v-else
    class="workspace-shell"
    :class="{ 'compact-shell': compactSidebar, 'unit-shell': isUnitDetail }"
  >
    <DiscoverySearch
      v-if="
        !isDiscovery &&
        !isMessages &&
        !isPostEditor &&
        !isOwnerApplication &&
        !isCreatorApplication &&
        !isUnitDetail &&
        !isOrders
      "
      v-model="searchForm"
    />
    <main
      id="main"
      class="workspace-main"
      :class="{ 'discovery-main': isDiscovery, 'is-feed': isDiscovery || isNotifications || isMessages }"
    >
      <RouterView :key="`${viewKey}:${user?.id ?? 'anonymous'}`" />
    </main>
  </div>
</template>
