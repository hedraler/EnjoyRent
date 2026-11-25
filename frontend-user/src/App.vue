<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { loadMe, logout, user } from './api'
import DiscoverySidebar from './components/DiscoverySidebar.vue'
import { refreshUnread } from './unread'
import DiscoverySearch from './components/DiscoverySearch.vue'
const router = useRouter()
const route = useRoute()
const isDiscovery = computed(() => route.path === '/' || route.path === '/find')
const isNotifications = computed(() => route.path === '/notifications')
const isMessages = computed(() => route.path === '/messages')
const searchForm = ref({ city: '', q: '' })
/** 跨页面搜索返回首页，首页读取相同的城市与关键词。 */
function searchHomes() {
  void router.push({
    path: '/find',
    query: { city: searchForm.value.city.trim(), q: searchForm.value.q.trim() },
  })
}
watch(
  () => [route.fullPath, user.value?.id],
  () => {
    void refreshUnread()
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
  <DiscoverySidebar :busy="busy" @leave="leave" />
  <div v-if="error" role="alert" class="alert global-alert discovery-alert">
    {{ error }} <button class="text-button" @click="error = ''">关闭</button>
  </div>
  <div class="workspace-shell">
    <DiscoverySearch v-if="!isDiscovery && !isMessages" v-model="searchForm" @search="searchHomes" />
    <main
      id="main"
      class="workspace-main"
      :class="{ 'discovery-main': isDiscovery, 'is-feed': isDiscovery || isNotifications || isMessages }"
    >
      <RouterView :key="`${$route.fullPath}:${user?.id ?? 'anonymous'}`" />
    </main>
  </div>
</template>
