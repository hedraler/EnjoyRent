<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { hasRole, user } from '../api'
import { unread } from '../unread'
import OutlineIcon from './OutlineIcon.vue'
import ThemeSwitch from './ThemeSwitch.vue'
defineProps<{ busy: boolean }>()
const emit = defineEmits<{ leave: [] }>()
const route = useRoute()
const compactLayout = window.matchMedia('(max-width: 900px)')
const open = ref<'mine' | 'more' | null>(null)
const mine = ref<HTMLButtonElement | null>(null),
  more = ref<HTMLButtonElement | null>(null),
  panel = ref<HTMLElement | null>(null)
const position = ref({ left: '220px', top: '200px' })
let timer: ReturnType<typeof setTimeout> | undefined
const personal = computed(
  () =>
    ['/me', '/me/coupons', '/favorites', '/orders', '/wallet', '/reports'].includes(route.path)
    || (route.path === '/service' && route.query.tab === 'deposits'),
)
/** 指针跨越触发项和浮层时保留菜单。 */
function leave() {
  open.value = null
  emit('leave')
}
function keepOpen() {
  clearTimeout(timer)
}
function scheduleClose() {
  clearTimeout(timer)
  timer = setTimeout(() => {
    if (panel.value?.contains(document.activeElement)) return
    open.value = null
  }, 220)
}
/** 在侧栏外定位浮层，更多向上展开并保持在窗口内。 */
async function show(kind: 'mine' | 'more') {
  keepOpen()
  open.value = kind
  await nextTick()
  const anchor = (kind === 'mine' ? mine.value : more.value)?.getBoundingClientRect()
  if (!anchor) return
  const height = panel.value?.offsetHeight ?? 200
  const width = panel.value?.offsetWidth ?? 236
  position.value = {
    left: `${Math.max(10, Math.min(anchor.right + 12, innerWidth - width - 10))}px`,
    top: `${compactLayout.matches
      ? kind === 'mine' ? Math.max(8, anchor.top - height - 8) : anchor.bottom + 8
      : Math.max(12, Math.min(kind === 'more' ? anchor.bottom - height : anchor.top, innerHeight - height - 12))}px`,
  }
}
function hover(kind: 'mine' | 'more', event: PointerEvent) {
  if (event.pointerType !== 'mouse' || compactLayout.matches) return
  if (open.value === kind) keepOpen()
  else void show(kind)
}
/** 切换桌面侧栏和底部导航时，原浮层不能跟到新的编辑区上方。 */
function resetLayout() {
  if (!open.value) return
  const anchor = open.value === 'mine' ? mine.value : more.value
  const restoreFocus = panel.value?.contains(document.activeElement)
  keepOpen()
  open.value = null
  if (restoreFocus) anchor?.focus({ preventScroll: true })
}
function resize() {
  if (open.value) void show(open.value)
}
function toggle(kind: 'mine' | 'more', event: MouseEvent) {
  if (event.detail > 0) {
    if (open.value === kind && compactLayout.matches) open.value = null
    else void show(kind)
    return
  }
  if (open.value === kind) {
    keepOpen()
    open.value = null
  } else void show(kind).then(() => panel.value?.querySelector<HTMLAnchorElement>('a')?.focus())
}
/** 外部点击或焦点离开收起；Escape收起后将焦点返回触发项。 */
function outside(event: Event) {
  const target = event.target as Node
  if (!panel.value?.contains(target) && !mine.value?.contains(target) && !more.value?.contains(target))
    open.value = null
}
function escape(event: KeyboardEvent) {
  if (event.key === 'Escape' && open.value) {
    const trigger = open.value === 'mine' ? mine.value : more.value
    open.value = null
    keepOpen()
    trigger?.focus()
  }
}
/** Teleport浮层的键盘焦点直接进入链接，边界Tab返回相邻全局入口。 */
function panelKeys(event: KeyboardEvent) {
  if (event.key !== 'Tab' || !panel.value) return
  const entries = [...panel.value.querySelectorAll<HTMLElement>('a,button:not(:disabled)')]
  if (
    (event.shiftKey && document.activeElement === entries[0]) ||
    (!event.shiftKey && document.activeElement === entries.at(-1))
  ) {
    event.preventDefault()
    const kind = open.value
    open.value = null
    keepOpen()
    if (event.shiftKey) (kind === 'mine' ? mine.value : more.value)?.focus()
    else if (kind === 'mine') more.value?.focus()
    else document.querySelector<HTMLButtonElement>('.discovery-sidebar .theme-switch')?.focus()
  }
}
watch(
  () => route.fullPath,
  () => {
    open.value = null
    keepOpen()
  },
)
onMounted(() => {
  compactLayout.addEventListener('change', resetLayout)
  window.addEventListener('resize', resize)
  document.addEventListener('pointerdown', outside)
  document.addEventListener('focusin', outside)
  document.addEventListener('keydown', escape)
})
onBeforeUnmount(() => {
  keepOpen()
  compactLayout.removeEventListener('change', resetLayout)
  window.removeEventListener('resize', resize)
  document.removeEventListener('pointerdown', outside)
  document.removeEventListener('focusin', outside)
  document.removeEventListener('keydown', escape)
})
</script>
<template>
  <aside class="discovery-sidebar">
    <RouterLink to="/" class="discovery-brand" aria-label="享租客首页"
      >享租客<span class="brand-dot"></span
    ></RouterLink>
    <nav class="discovery-nav" aria-label="主导航">
      <RouterLink
        to="/"
        class="discovery-nav-item"
        aria-label="首页"
        active-class=""
        exact-active-class="is-current"
        ><OutlineIcon name="home" /><span>首页</span></RouterLink
      >
      <RouterLink to="/find" class="discovery-nav-item" aria-label="找房" active-class="is-current"
        :class="{ 'is-current': route.name === 'unit-detail' }"
        ><OutlineIcon name="search" /><span>找房</span></RouterLink
      >
      <RouterLink to="/posts/new" class="discovery-nav-item" aria-label="发布帖子" active-class="is-current"
        ><OutlineIcon name="plus" /><span>发布帖子</span></RouterLink
      >
      <RouterLink to="/notifications" class="discovery-nav-item" aria-label="通知" active-class="is-current"
        :class="{ 'is-current': route.path.startsWith('/service/notices/') || (route.path === '/service' && (!route.query.tab || route.query.tab === 'notifications')) }"
        ><OutlineIcon name="bell" /><span>通知</span
        ><small
          v-if="unread.notifications"
          class="sidebar-count"
          :aria-label="`${unread.notifications}条未读通知`"
          >{{ unread.notifications > 99 ? '99+' : unread.notifications }}</small
        ></RouterLink
      >
      <RouterLink to="/messages" class="discovery-nav-item" aria-label="消息" active-class="is-current"
        ><OutlineIcon name="message" /><span>消息</span
        ><small v-if="unread.messages" class="sidebar-count" :aria-label="`${unread.messages}个未读会话`">{{
          unread.messages > 99 ? '99+' : unread.messages
        }}</small></RouterLink
      >
      <button
        ref="mine"
        class="discovery-nav-item sidebar-disclosure"
        :class="{ 'is-current': personal || open === 'mine' }"
        aria-label="我的"
        :aria-expanded="open === 'mine'"
        aria-controls="sidebar-mine"
        @pointermove="hover('mine', $event)"
        @pointerleave="$event.pointerType === 'mouse' && scheduleClose()"
        @click="toggle('mine', $event)"
      >
        <OutlineIcon name="user" /><span>我的</span
        ><OutlineIcon name="chevron" :size="15" class="sidebar-chevron" />
      </button>
    </nav>
    <div class="discovery-sidebar-bottom">
      <RouterLink v-if="!user" to="/login" class="discovery-login" aria-label="登录 / 注册">登录<span> / 注册</span></RouterLink>
      <span v-else class="sidebar-account-name">{{ user.username }}</span>
      <button
        ref="more"
        class="discovery-nav-item sidebar-disclosure sidebar-more"
        :class="{
          'is-current':
            open === 'more' || route.path === '/me/profile' || route.path.startsWith('/creator') || route.path.startsWith('/owner'),
        }"
        aria-label="更多"
        :aria-expanded="open === 'more'"
        aria-controls="sidebar-more"
        @pointermove="hover('more', $event)"
        @pointerleave="$event.pointerType === 'mouse' && scheduleClose()"
        @click="toggle('more', $event)"
      >
        <OutlineIcon name="more" /><span>更多</span>
      </button>
      <ThemeSwitch show-label />
    </div>
    <Teleport to="body">
      <nav
        v-if="open"
        :id="`sidebar-${open}`"
        ref="panel"
        class="sidebar-popover"
        :style="position"
        :aria-label="open === 'mine' ? '个人菜单' : '更多菜单'"
        @keydown="panelKeys"
        @pointerenter="keepOpen"
        @pointerleave="scheduleClose"
      >
        <template v-if="open === 'mine'"
          ><RouterLink to="/me"><OutlineIcon name="user" :size="19" />我的主页</RouterLink
          ><RouterLink to="/favorites"><OutlineIcon name="star" :size="19" />我的收藏</RouterLink
          ><RouterLink to="/orders"><OutlineIcon name="calendar" :size="19" />我的订单</RouterLink
          ><RouterLink to="/me/coupons"><OutlineIcon name="ticket" :size="19" />我的优惠券</RouterLink>
          <RouterLink to="/service?tab=deposits"><OutlineIcon name="bill" :size="19" />预约款记录</RouterLink>
          <RouterLink v-if="hasRole('OWNER') || hasRole('CREATOR')" to="/wallet"><OutlineIcon name="wallet" :size="19" />推广钱包</RouterLink>
          <RouterLink to="/reports"><OutlineIcon name="shield" :size="19" />举报与投诉</RouterLink>
        </template
        >
        <template v-else
          ><RouterLink
            :to="hasRole('CREATOR') ? '/creator' : '/creator-application'"
            :target="hasRole('CREATOR') ? '_blank' : undefined"
            :rel="hasRole('CREATOR') ? 'noopener' : undefined"
            ><OutlineIcon name="file" :size="19" />{{
              hasRole('CREATOR') ? '创作者工作台' : '申请成为创作者'
            }}</RouterLink
          ><RouterLink v-if="hasRole('OWNER')" to="/owner" target="_blank" rel="noopener"
            ><OutlineIcon name="building" :size="19" />房东工作台<span aria-hidden="true" class="owner-new-tab">↗</span></RouterLink
          ><RouterLink v-else to="/owner-application"
            ><OutlineIcon name="building" :size="19" />房东认证</RouterLink
          >
          <hr />
          <RouterLink to="/me/profile">个人资料</RouterLink
          ><button v-if="user" :disabled="busy" @click="leave">退出登录</button></template
        >
      </nav>
    </Teleport>
  </aside>
</template>
