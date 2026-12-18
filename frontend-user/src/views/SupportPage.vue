<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request } from '../api'
import { refreshUnread } from '../unread'
import { localTime, money, type Page } from '../types'
import { emptyPage, type Post } from '../journey'
import PaginationBar from '../components/PaginationBar.vue'
import BusinessNoticesPage from './BusinessNoticesPage.vue'
interface Deposit {
  id: number
  bookingId: number
  kind: string
  amountFen: number
  reason: string
  createdAt: string
}
const router = useRouter()
const route = useRoute()
const initialTab = String(route.query.tab ?? 'notifications')
const tab = ref(
    ['notifications', 'favorites', 'deposits'].includes(initialTab)
      ? initialTab
      : 'notifications',
  ),
  favorites = ref(emptyPage<Post>()),
  deposits = ref(emptyPage<Deposit>())
const error = ref(''),
  notice = ref(''),
  busy = ref(false)
const loading = ref(false)
let loadSequence = 0
let mounted = false

async function load(page = 1, background = false) {
  const sequence = ++loadSequence
  const requestedTab = tab.value
  if (!background) {
    loading.value = true
    error.value = ''
  }
  try {
    const path = tab.value === 'deposits' ? 'me/deposit-transactions' : tab.value
    const result = await request<Page<unknown>>(`/api/${path}?page=${page}`)
    if (sequence !== loadSequence || !mounted || requestedTab !== tab.value) return
    if (tab.value === 'favorites') favorites.value = result as Page<Post>
    if (tab.value === 'deposits') deposits.value = result as Page<Deposit>
  } catch (e) {
    if (sequence === loadSequence) error.value = (e as Error).message
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}
async function act(work: () => Promise<unknown>) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await work()
    await refreshUnread()
    await load()
    notice.value = '操作已完成'
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
const depositName = (kind: string): string =>
  ({ PAY: '模拟付款', REFUND: '全额退款', RENT_CREDIT: '抵首笔租金', COMPENSATE: '核实爽约后补偿房东' })[
    kind
  ] ?? kind
const tabs = [
  { id: 'notifications', name: '业务通知' },
  { id: 'conversations', name: '文字咨询' },
  { id: 'favorites', name: '我的收藏' },
  { id: 'deposits', name: '预约款记录' },
  { id: 'profile', name: '个人资料' },
]
/** 文字咨询进入独立消息页，其余服务保留原栏目。 */
function switchTab(id: string) {
  if (id === 'notifications') {
    void router.push('/service')
    return
  }
  if (id === 'conversations') {
    void router.push('/messages')
    return
  }
  if (id === 'profile') {
    void router.push('/me/profile')
    return
  }
  if (id === 'favorites') void router.push('/favorites')
  else void router.push({ path: '/service', query: { tab: id } })
}
onMounted(() => {
  mounted = true
  if (tab.value !== 'notifications') void load()
})
onUnmounted(() => {
  mounted = false
  loadSequence++
})
</script>
<template>
  <BusinessNoticesPage v-if="tab === 'notifications'" />
  <section v-else class="container page service-page">
    <header class="page-heading">
      <div>
        <h1>消息与服务</h1>
        <p class="muted">查看通知、联系房东，处理个人资料与业务事项。</p>
      </div>
      <button class="secondary" @click="load()">刷新</button>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <p v-if="notice" role="status" class="quiet-note">{{ notice }}</p>
    <div class="service-layout">
      <aside class="service-nav" aria-label="服务栏目">
        <button v-for="t in tabs" :key="t.id" :aria-pressed="tab === t.id" @click="switchTab(t.id)">
          {{ t.name }}
        </button>
      </aside>
      <div class="service-content">
        <p v-if="loading" class="empty-state" role="status">正在读取服务记录…</p>
        <template v-else>
          <template v-if="tab === 'favorites'"
            ><article v-for="p in favorites.items" :key="p.id" class="panel">
              <h2>{{ p.title }}</h2>
              <p class="description">{{ p.body }}</p>
              <RouterLink :to="'/posts/' + p.id">查看帖子</RouterLink
              ><button
                class="text-button"
                :disabled="busy"
                @click="act(() => request(`/api/favorites/${p.id}`, { method: 'DELETE' }))"
              >
                取消收藏
              </button>
            </article>
            <p v-if="!favorites.items.length" class="empty-state">暂无仍公开的收藏内容。</p>
            <PaginationBar
              :page="favorites.page"
              :size="favorites.size"
              :total="favorites.total"
              @change="load"
          /></template>
          <template v-if="tab === 'deposits'"
            ><article v-for="d in deposits.items" :key="d.id" class="panel">
              <h2>预约 #{{ d.bookingId }} · ¥{{ money(d.amountFen) }}</h2>
              <p>{{ depositName(d.kind) }}</p>
              <p>{{ d.reason }}</p>
              <p class="hint">{{ localTime(d.createdAt) }}</p>
            </article>
            <p v-if="!deposits.items.length" class="empty-state">暂无预约款流水。</p>
            <PaginationBar :page="deposits.page" :size="deposits.size" :total="deposits.total" @change="load"
          /></template>
        </template>
      </div>
    </div>
  </section>
</template>
