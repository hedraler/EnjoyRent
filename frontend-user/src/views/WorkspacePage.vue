<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, ref, shallowRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { user } from '../api'
import { refreshUnread, unread } from '../unread'
import { ownerApi, ownerContext, useOwnerRead, type OwnerInbox, type OwnerPanel } from '../owner-workspace'
import OutlineIcon from '../components/OutlineIcon.vue'
import ThemeSwitch from '../components/ThemeSwitch.vue'
import WorkspaceRail from '../components/WorkspaceRail.vue'
import OwnerWorkspaceDrawer from '../components/OwnerWorkspaceDrawer.vue'
import '../owner-workspace.css'
const route = useRoute(),
  router = useRouter()
const links = [
  { to: '/owner', label: '工作台首页', icon: 'home' },
  { to: '/owner/properties', label: '房源管理', icon: 'building' },
  { to: '/owner/bookings', label: '接待预约', icon: 'calendar' },
  { to: '/owner/contracts', label: '租赁合同', icon: 'file' },
  { to: '/owner/cooperations', label: '推广合作', icon: 'cooperation' },
  { to: '/owner/wallet', label: '推广预算', icon: 'wallet' },
  { to: '/owner/coupons', label: '优惠券活动', icon: 'ticket' },
]
const active = computed(() => links.slice(1).find((link) => route.path.startsWith(link.to)) ?? links[0]!)
const panel = shallowRef<OwnerPanel | null>(null),
  noticeOpenCount = ref(0),
  revision = ref(0),
  noticeRevision = ref(0),
  message = ref('')
const authorized = computed(() => !!user.value?.roles.includes('OWNER'))
const { data: inbox } = useOwnerRead<OwnerInbox>(
  () => (authorized.value ? ownerApi + '/notices?page=1&size=1' : ''),
  noticeRevision,
)
const { data: profile } = useOwnerRead<{ displayName: string }>(() =>
  authorized.value ? '/api/profile' : '',
)
const displayName = computed(() => profile.value?.displayName || user.value?.username || '')
let timer: number | undefined
provide(ownerContext, {
  revision,
  open: (value) => {
    panel.value = value
  },
})
function refresh() {
  revision.value++
  noticeRevision.value++
}
function saved(text: string) {
  panel.value = null
  refresh()
  message.value = text
  window.clearTimeout(timer)
  timer = window.setTimeout(() => {
    message.value = ''
  }, 4500)
}
function didRead() {
  noticeRevision.value++
  void refreshUnread()
}
watch(
  () => route.fullPath,
  () => {
    panel.value = null
    message.value = ''
    window.scrollTo(0, 0)
  },
)
watch(
  authorized,
  (allowed) => {
    if (!allowed)
      void router.replace(
        user.value ? '/owner-application' : { path: '/login', query: { redirect: route.fullPath } },
      )
  },
  { immediate: true },
)
function onVisibility() {
  if (document.visibilityState === 'visible' && authorized.value) refresh()
}
onMounted(() => document.addEventListener('visibilitychange', onVisibility))
onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', onVisibility)
  window.clearTimeout(timer)
})
</script>
<template>
  <div v-if="authorized" class="owner-app" :class="{ 'owner-reception-shell': route.path === '/owner/bookings' }">
    <header class="ow-topbar">
      <div class="ow-identity">
        <RouterLink to="/owner" class="ow-brand" aria-label="享租客房东工作台首页">享租客<i /></RouterLink
        ><span class="ow-brand-rule" /><b>房东工作台</b>
      </div>
      <div class="ow-top-actions">
        <RouterLink class="ow-back-link" to="/"><OutlineIcon name="back" :size="16" />返回享租客</RouterLink
        ><span class="ow-bar-rule" />
        <ThemeSwitch />
        <button class="ow-icon-btn" aria-label="查看房东业务通知" @click="panel = { kind: 'notices' }">
          <OutlineIcon name="bell" :size="21" /><i
            v-if="inbox?.unreadTotal"
            :title="inbox.unreadTotal + ' 条未读通知'"
          />
        </button>
        <RouterLink
          class="ow-icon-btn"
          to="/owner/messages"
          target="_blank"
          rel="noopener"
          aria-label="打开消息中心，新标签页"
          ><OutlineIcon name="message" :size="20"/><i v-if="unread.messages" aria-label="房东未读消息" /></RouterLink>
        <RouterLink to="/me/profile" target="_blank" rel="noopener" class="ow-account"
          ><span class="ow-avatar">{{ displayName.slice(0, 1) }}</span
          ><span>{{ displayName }}</span></RouterLink
        >
      </div>
    </header>
    <WorkspaceRail class="ow-rail" label="房东工作台菜单">
      <RouterLink class="ow-publish" to="/owner/properties/new"
        ><OutlineIcon name="plus" :size="18" />发布房源</RouterLink
      >
      <nav aria-label="房东工作台导航">
        <RouterLink v-for="l in links" :key="l.to" v-slot="{ href, navigate }" :to="l.to" custom
          ><a :href="href" :aria-current="active.to === l.to ? 'page' : undefined" @click="navigate"
            ><OutlineIcon :name="l.icon" :size="19" />{{ l.label }}</a
          ></RouterLink
        >
      </nav>
      <div class="ow-rail-foot">
        <RouterLink to="/me/profile" target="_blank" rel="noopener"
          ><OutlineIcon name="user" :size="16" />个人资料</RouterLink
        >
      </div>
    </WorkspaceRail>
    <main id="main" class="ow-canvas" tabindex="-1"><RouterView :key="route.fullPath + ':' + noticeOpenCount" /></main>
    <OwnerWorkspaceDrawer
      :panel="panel"
      @open="panel = $event"
      @close="panel = null"
      @saved="saved"
      @stale="refresh"
      @read="didRead"
      @reopen="noticeOpenCount++"
    />
    <p v-if="message" class="ow-toast ow-show" role="status">{{ message }}</p>
  </div>
</template>
