<script setup lang="ts">
import '../creator-workspace.css'
import '../creator-workspace-overrides.css'
import '../creator-management.css'
import '../creator-discovery.css'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { request, user } from '../api'
import { unread } from '../unread'
import OutlineIcon from '../components/OutlineIcon.vue'
import ThemeSwitch from '../components/ThemeSwitch.vue'
import WorkspaceRail from '../components/WorkspaceRail.vue'
const name = ref(user.value?.username || '')
const route = useRoute()
const cooperationActive = computed(() => ['/creator/cooperations', '/creator/discover'].includes(route.path))
const cooperationOpen = ref(cooperationActive.value)
const cooperationGroup = ref<HTMLElement | null>(null)
let collapseTimer: ReturnType<typeof setTimeout> | undefined
function expandCooperations() {
  clearTimeout(collapseTimer)
  cooperationOpen.value = true
}
function expandDesktop() {
  if (!cooperationGroup.value?.closest('dialog')) expandCooperations()
}
function collapseCooperations() {
  clearTimeout(collapseTimer)
  collapseTimer = setTimeout(() => {
    if (
      !cooperationActive.value &&
      !cooperationGroup.value?.contains(document.activeElement) &&
      !cooperationGroup.value?.matches(':hover')
    )
      cooperationOpen.value = false
  }, 180)
}
function focusCooperationChild(event: KeyboardEvent) {
  event.preventDefault()
  expandCooperations()
  requestAnimationFrame(() => cooperationGroup.value?.querySelector<HTMLAnchorElement>('a')?.focus())
}
watch(cooperationActive, (value) => {
  cooperationOpen.value = value
})
const links = [
  { to: '/creator', name: '工作台首页', icon: 'home' },
  { to: '/creator/posts', name: '内容管理', icon: 'file' },
  {
    to: '/creator/cooperations',
    name: '推广合作',
    icon: 'cooperation',
    children: [
      { to: '/creator/cooperations', name: '合作房源' },
      { to: '/creator/discover', name: '寻找合作' },
    ],
  },
  { to: '/creator/rewards', name: '推荐收益', icon: 'chart' },
  { to: '/creator/wallet', name: '我的资金', icon: 'wallet' },
]
let alive = true
onMounted(async () => {
  try {
    const profile = await request<{ displayName: string }>('/api/profile')
    if (alive && profile.displayName) name.value = profile.displayName
  } catch {
    /* 已验证账号名仍可展示，不阻断工作台导航。 */
  }
})
onBeforeUnmount(() => {
  alive = false
  clearTimeout(collapseTimer)
})
</script>
<template>
  <div class="creator-app">
    <header class="cw-topbar">
      <div class="cw-brand-wrap">
        <RouterLink to="/creator" class="cw-brand" aria-label="享租客创作者首页">享租客<i></i></RouterLink
        ><span class="cw-brand-rule"></span><span class="cw-workspace-name">创作者工作台</span>
      </div>
      <div class="cw-top-actions">
        <RouterLink class="cw-back-home" to="/"
          ><OutlineIcon name="back" class="cw-icon" />返回享租客</RouterLink
        ><span class="cw-top-divider"></span>
        <ThemeSwitch />
        <RouterLink
          to="/notifications"
          target="_blank"
          rel="noopener"
          class="cw-icon-button"
          aria-label="打开通知中心"
          ><OutlineIcon name="bell" class="cw-icon" /><i v-if="unread.notifications" class="cw-unread"></i
        ></RouterLink>
        <RouterLink
          to="/creator/messages"
          target="_blank"
          rel="noopener"
          class="cw-icon-button"
          aria-label="打开消息中心"
          ><OutlineIcon name="message" class="cw-icon" /><i v-if="unread.messages" class="cw-unread"></i
        ></RouterLink>
        <RouterLink to="/me" target="_blank" rel="noopener" class="cw-account"
          ><span class="cw-avatar">{{ name.slice(0, 1) }}</span
          ><span>{{ name }}</span
          ><OutlineIcon name="chevron" class="cw-icon"
        /></RouterLink>
      </div>
    </header>
    <WorkspaceRail class="cw-sidebar" label="创作者侧栏">
      <RouterLink class="cw-publish" to="/creator/publish"
        ><OutlineIcon name="plus" class="cw-icon" />发布推广帖</RouterLink
      >
      <nav aria-label="创作者导航">
        <template v-for="link in links" :key="link.to">
          <div
            v-if="link.children"
            :ref="
              (el) => {
                cooperationGroup = el as HTMLElement | null
              }
            "
            class="cw-nav-group"
            @pointerenter="$event.pointerType === 'mouse' && expandDesktop()"
            @pointerleave="$event.pointerType === 'mouse' && collapseCooperations()"
            @focusin="expandDesktop"
            @focusout="collapseCooperations"
          >
            <button
              class="cw-nav-item cw-nav-group-trigger"
              :class="{ current: cooperationActive }"
              :aria-expanded="cooperationOpen"
              aria-controls="creator-cooperation-menu"
              @click="cooperationOpen = cooperationActive || !cooperationOpen"
              @keydown.down="focusCooperationChild"
            >
              <OutlineIcon :name="link.icon" class="cw-icon" />{{ link.name }}
              <OutlineIcon name="chevron" class="cw-group-chevron" :size="14" />
            </button>
            <div v-show="cooperationOpen" id="creator-cooperation-menu" class="cw-submenu">
              <RouterLink
                v-for="child in link.children"
                :key="child.to"
                :to="child.to"
                exact-active-class="active"
                >{{ child.name }}</RouterLink
              >
            </div>
          </div>
          <RouterLink v-else :to="link.to" class="cw-nav-item" exact-active-class="active"
            ><OutlineIcon :name="link.icon" class="cw-icon" />{{ link.name }}</RouterLink
          >
        </template>
      </nav>
      <div class="cw-sidebar-bottom">
        <RouterLink to="/me/profile" target="_blank" rel="noopener" class="cw-nav-item"
          ><OutlineIcon name="user" class="cw-icon" />个人资料</RouterLink
        >
        <p class="cw-sidebar-foot">享租客 · 创作者服务</p>
      </div>
    </WorkspaceRail>
    <main id="main" class="cw-main">
      <div>
        <RouterView :key="$route.fullPath" />
      </div>
      <footer class="cw-canvas-footer">
        <span>真实分享 · 清晰合作 · 收益可查</span><span>享租客创作者工作台</span>
      </footer>
    </main>
  </div>
</template>
