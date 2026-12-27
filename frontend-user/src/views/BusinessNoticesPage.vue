<script setup lang="ts">
import '../business-notices.css'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { post, request, user } from '../api'
import { refreshUnread } from '../unread'
import { localTime } from '../types'
import {
  businessDate,
  inboxQuery,
  monthDay,
  nextStep,
  positiveId,
  recordLink,
  useBusinessLetter,
  type BusinessNotice,
  type Inbox,
} from '../business-notices'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import NoticeProperty from '../components/NoticeProperty.vue'

const route = useRoute(),
  router = useRouter()
const selected = computed(() => positiveId(route.query.notice))
const page = computed(() => Math.min(10000, positiveId(route.query.page) || 1))
const onlyUnread = computed(() => route.query.unread === '1')
const { letter, facts, error: letterError, now, reload } = useBusinessLetter(selected)
const step = computed(() => (letter.value ? nextStep(letter.value, user.value?.id ?? 0, now.value) : null))
const data = ref<Inbox>({ items: [], page: 1, size: 10, total: 0, unreadTotal: 0 })
const loading = ref(false),
  listError = ref(''),
  readError = ref('')
const list = ref<HTMLElement | null>(null),
  dialog = ref<HTMLDialogElement | null>(null),
  filter = ref<HTMLButtonElement | null>(null)
const opened = ref<BusinessNotice | null>(null),
  hint = ref<BusinessNotice | null>(null),
  tooltip = ref<HTMLElement | null>(null)
const failedRead = ref<BusinessNotice | null>(null)
const tipStyle = ref({ left: '0px', top: '0px' })
const reading = new Set<number>()
let generation = 0,
  alive = true,
  lastIndex = 0,
  hideTimer: ReturnType<typeof setTimeout> | undefined
let restoreListPosition = !!selected.value && typeof window.history.state?.noticeScroll === 'number'
let focusNext =
  !!selected.value && String(window.history.state?.forward ?? '').startsWith('/service/notices/')

const visible = computed(() => {
  const active = hint.value || (selected.value ? letter.value?.notice || opened.value : null)
  if (!active || data.value.items.some((n) => n.id === active.id)) return data.value.items
  return [active, ...data.value.items].sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id - a.id)
})
const dateKey = (value: string | number) =>
  businessDate(value, { year: 'numeric', month: '2-digit', day: '2-digit' })
const groups = computed(() => {
  const today = dateKey(now.value),
    yesterday = dateKey(now.value - 86400000)
  const map = new Map<string, { key: string; name: string; date: string; rows: BusinessNotice[] }>()
  for (const n of visible.value) {
    const key = dateKey(n.createdAt)
    const name = key === today ? '今天' : key === yesterday ? '昨天' : monthDay(n.createdAt)
    const prefix =
      key === today || key === yesterday
        ? monthDay(n.createdAt)
        : businessDate(n.createdAt, { year: 'numeric' })
    const date = `${prefix} · ${businessDate(n.createdAt, { weekday: 'long' })}`
    if (!map.has(key)) map.set(key, { key, name, date, rows: [] })
    map.get(key)!.rows.push(n)
  }
  return [...map.values()]
})
function listQuery() {
  return inboxQuery(route.query)
}
async function load(background = false) {
  const seq = ++generation
  if (!background) loading.value = true
  listError.value = ''
  try {
    const result = await request<Inbox>(
      `/api/me/business-notices?page=${page.value}&size=10&onlyUnread=${onlyUnread.value}`,
    )
    if (seq !== generation || !alive) return
    data.value = result
    if (restoreListPosition) {
      restoreListPosition = false
      lastIndex = window.history.state.noticeIndex ?? 0
      await nextTick()
      document.getElementById('main')?.scrollTo(0, window.history.state?.noticeScroll ?? 0)
    }
    const last = Math.max(1, Math.ceil(result.total / result.size))
    if (!selected.value && !hint.value && page.value > last) changePage(last)
  } catch (e) {
    if (seq === generation && alive) listError.value = (e as Error).message
  } finally {
    if (seq === generation && alive) loading.value = false
  }
}
function changePage(n: number) {
  dismissHint()
  void router.replace({ path: '/service', query: { ...listQuery(), page: n > 1 ? String(n) : undefined } })
}
function toggleFilter() {
  dismissHint()
  void router.replace({ path: '/service', query: onlyUnread.value ? {} : { unread: '1' } })
}
function rowButton(id: number) {
  return list.value?.querySelector<HTMLButtonElement>(`[data-notice="${id}"]`)
}
async function focusRow(id: number) {
  await nextTick()
  const buttons = list.value?.querySelectorAll<HTMLButtonElement>('[data-notice]')
  const target =
    rowButton(id) ?? (buttons?.length ? buttons[Math.min(lastIndex, buttons.length - 1)] : filter.value)
  target?.focus({ preventScroll: true })
}
async function markRead(n: BusinessNotice) {
  if (n.readAt || reading.has(n.id)) return
  reading.add(n.id)
  readError.value = ''
  try {
    await post(`/api/notifications/${n.id}/read`, {})
    if (failedRead.value?.id === n.id) failedRead.value = null
    if (alive) {
      const readAt = new Date().toISOString()
      if (opened.value?.id === n.id) opened.value = { ...opened.value, readAt }
      if (hint.value?.id === n.id) hint.value = { ...hint.value, readAt }
      if (letter.value?.notice.id === n.id) letter.value.notice.readAt = readAt
      await load(true)
    }
    await refreshUnread()
  } catch (e) {
    if (alive) {
      readError.value = (e as Error).message
      failedRead.value = n
    }
  } finally {
    reading.delete(n.id)
  }
}
function locateHint() {
  const n = hint.value,
    tip = tooltip.value
  if (!n || !tip) return
  const button = rowButton(n.id)
  if (!button) return dismissHint()
  const bounds = button.getBoundingClientRect(),
    anchor = button.querySelector('.bn-affordance')!.getBoundingClientRect()
  const copy = button.querySelector('.bn-row-copy')!.getBoundingClientRect()
  const main = document.getElementById('main')?.getBoundingClientRect()
  if (bounds.bottom <= (main?.top ?? 0) || bounds.top >= innerHeight) return dismissHint()
  const { width, height } = tip.getBoundingClientRect()
  const left = anchor.left - copy.right > width + 25
  tip.dataset.place = left ? 'left' : bounds.bottom + height + 10 <= innerHeight ? 'below' : 'above'
  tipStyle.value = {
    left: `${Math.max(8, Math.min(innerWidth - width - 8, left ? anchor.left - width - 12 : anchor.right - width))}px`,
    top: `${left ? anchor.top + (anchor.height - height) / 2 : tip.dataset.place === 'above' ? bounds.top - height - 7 : bounds.bottom + 7}px`,
  }
}
function dismissHint(restore = false) {
  clearTimeout(hideTimer)
  const id = hint.value?.id
  hint.value = null
  if (restore && id) void focusRow(id)
}
function startHintTimer() {
  clearTimeout(hideTimer)
  hideTimer = setTimeout(() => {
    const restore = !!hint.value && document.activeElement === rowButton(hint.value.id)
    dismissHint(restore)
    if (onlyUnread.value && !data.value.items.length) void load(true)
  }, 5000)
}
function keepHint() {
  clearTimeout(hideTimer)
}
async function open(n: BusinessNotice) {
  dismissHint()
  if (n.kind === 'CASE') {
    if (reading.has(n.id)) return
    await markRead(n)
    if (alive && failedRead.value?.id !== n.id)
      await router.push({ path: '/me/cases', query: n.caseId ? { id: n.caseId } : {} })
    return
  }
  lastIndex = Math.max(
    0,
    [...(list.value?.querySelectorAll('[data-notice]') ?? [])].indexOf(rowButton(n.id)!),
  )
  if (n.workspace) {
    hint.value = n
    void markRead(n)
    await nextTick()
    locateHint()
    startHintTimer()
    return
  }
  opened.value = n
  await router.push({
    path: '/service',
    query: { ...listQuery(), notice: String(n.id) },
    state: { noticeScroll: document.getElementById('main')?.scrollTop ?? 0, noticeIndex: lastIndex },
  })
}
function close() {
  const to = { path: '/service', query: listQuery() }
  if (window.history.state?.back === router.resolve(to).fullPath) router.back()
  else void router.replace(to)
}
function key(event: KeyboardEvent) {
  if (event.key === 'Escape' && hint.value) dismissHint(true)
}
function outside(event: PointerEvent) {
  if (hint.value && !(event.target as Element).closest('[data-notice],.bn-tip')) dismissHint()
}
watch(
  [page, onlyUnread],
  () => {
    dismissHint()
    void load()
  },
  { immediate: true },
)
watch(
  () => letter.value?.notice,
  (n) => {
    if (n) void markRead(n)
  },
)
watch(
  () => step.value?.id,
  async (id) => {
    if (id && focusNext) {
      focusNext = false
      await nextTick()
      dialog.value?.querySelector<HTMLElement>('.bn-primary')?.focus({ preventScroll: true })
    }
  },
)
watch(
  [selected, dialog],
  async ([id], old) => {
    if (!dialog.value) return
    if (id) {
      dismissHint()
      if (!dialog.value.open) dialog.value.showModal()
    } else if (dialog.value.open) {
      dialog.value.close()
      opened.value = null
      readError.value = ''
      if (onlyUnread.value) await load(true)
      if (old?.[0]) await focusRow(old[0])
    }
  },
  { flush: 'post', immediate: true },
)
function refreshList() {
  void load(true)
}
onMounted(() => {
  window.addEventListener('focus', refreshList)
  window.addEventListener('business-inbox-updated', refreshList)
  window.addEventListener('resize', locateHint)
  document.addEventListener('scroll', locateHint, true)
  document.addEventListener('keydown', key)
  document.addEventListener('pointerdown', outside)
})
onBeforeUnmount(() => {
  alive = false
  generation++
  clearTimeout(hideTimer)
  window.removeEventListener('focus', refreshList)
  window.removeEventListener('business-inbox-updated', refreshList)
  window.removeEventListener('resize', locateHint)
  document.removeEventListener('scroll', locateHint, true)
  document.removeEventListener('keydown', key)
  document.removeEventListener('pointerdown', outside)
})
</script>

<template>
  <section class="bn-ui bn-page" aria-labelledby="bn-title">
    <RouterLink class="bn-back" to="/notifications"
      ><OutlineIcon name="back" :size="16" />返回互动通知</RouterLink
    >
    <header class="bn-head">
      <div>
        <h1 id="bn-title">业务通知</h1>
        <span>{{ data.unreadTotal }} 条未读</span>
      </div>
      <button ref="filter" class="bn-filter" role="switch" :aria-checked="onlyUnread" @click="toggleFilter">
        <i aria-hidden="true"></i>只看未读
      </button>
    </header>
    <p v-if="listError || readError" class="alert" role="alert">
      {{ listError || readError }}
      <button class="text-button" @click="listError ? load() : failedRead && markRead(failedRead)">
        重试
      </button>
    </p>
    <div ref="list" :aria-busy="loading" aria-label="业务通知列表">
      <section v-for="group in groups" :key="group.key" class="bn-day">
        <h2>
          {{ group.name }}<small>{{ group.date }}</small>
        </h2>
        <ul>
          <li v-for="n in group.rows" :key="n.id">
            <button
              class="bn-row"
              :class="{ 'is-unread': !n.readAt, 'is-selected': selected === n.id || hint?.id === n.id }"
              :data-notice="n.id"
              :aria-haspopup="n.workspace ? undefined : 'dialog'"
              :aria-describedby="hint?.id === n.id ? 'bn-tip' : undefined"
              @click="open(n)"
            >
              <span class="bn-icon" :class="{ general: n.workspace }"
                ><OutlineIcon
                  :name="
                    n.workspace
                      ? 'desktop'
                      : n.kind === 'BOOKING'
                        ? 'calendar'
                        : n.kind === 'RENT_BILL'
                          ? 'bill'
                          : 'file'
                  "
                  :size="22"
              /></span>
              <span class="bn-row-copy"
                ><strong>{{ n.title }}</strong
                ><span>{{ n.intro }}</span></span
              >
              <span class="bn-affordance"
                ><OutlineIcon :name="n.workspace ? 'info' : 'next'" :size="17" /></span
              ><span v-if="!n.readAt" class="visually-hidden">未读</span>
            </button>
          </li>
        </ul>
      </section>
      <div v-if="!groups.length && !listError" class="bn-empty" role="status">
        <OutlineIcon name="mail" :size="30" />
        <h2>{{ loading ? '正在读取业务通知…' : onlyUnread ? '未读通知已读完' : '暂无业务通知' }}</h2>
        <button v-if="onlyUnread && !loading" class="text-button" @click="toggleFilter">查看全部通知</button>
      </div>
      <PaginationBar :page="data.page" :size="data.size" :total="data.total" @change="changePage" />
    </div>
    <div
      v-if="hint"
      id="bn-tip"
      ref="tooltip"
      class="bn-tip"
      role="status"
      :style="tipStyle"
      @pointerenter="keepHint"
      @pointerleave="startHintTimer"
    >
      该内容需要前往<RouterLink :to="hint.workspace === '房东工作台' ? '/owner' : '/creator'" target="_blank" rel="noopener">【{{ hint.workspace }}】</RouterLink>才可进行查看哦
    </div>
    <dialog
      ref="dialog"
      class="bn-letter"
      aria-labelledby="bn-letter-title"
      @cancel.prevent="close"
      @click="
        (e) => {
          if (e.target === dialog) close()
        }
      "
    >
      <div class="bn-drawer">
        <header class="bn-drawer-bar">
          <span><OutlineIcon name="mail" :size="18" />通知详情</span>
          <button class="bn-close" aria-label="关闭通知详情" autofocus @click="close">
            <OutlineIcon name="close" :size="19" />
          </button>
        </header>
        <article class="bn-letter-content">
          <h2 id="bn-letter-title">{{ letter?.notice.title ?? opened?.title ?? '通知详情' }}</h2>
          <template v-if="letter && facts"
            ><p class="bn-time">发送于 {{ localTime(letter.notice.createdAt) }}</p>
            <p class="bn-body">{{ letter.body }}</p>
            <NoticeProperty :home="letter.home" layout="letter" />
            <dl class="bn-highlights">
              <div v-for="[label, value, unit] in facts.highlights" :key="label">
                <dt>{{ label }}</dt>
                <dd>
                  {{ value }}<small v-if="unit">{{ unit }}</small>
                </dd>
              </div>
            </dl>
            <dl class="bn-fields">
              <div v-for="[label, value] in facts.fields" :key="label">
                <dt>{{ label }}</dt>
                <dd>{{ value }}</dd>
              </div>
            </dl></template
          >
          <p v-else-if="letterError" class="alert" role="alert">
            {{ letterError }} <button class="text-button" @click="reload()">重新读取</button>
          </p>
          <p v-else class="bn-body" role="status">正在读取通知详情…</p>
          <p v-if="readError" class="alert" role="alert">
            {{ readError }}
            <button v-if="letter" class="text-button" @click="markRead(letter.notice)">重新标记已读</button>
          </p>
        </article>
        <footer class="bn-drawer-footer">
          <div v-if="step" class="bn-progress">
            <strong :class="step.tone">{{ step.status }}</strong
            ><span>{{ step.note }}</span>
          </div>
          <p v-if="letter && !step" role="status">关联业务记录暂不可用。</p>
          <div class="bn-actions">
            <button class="bn-secondary" @click="close">返回列表</button>
            <RouterLink v-if="step" class="bn-primary" :to="recordLink(selected, step, route.query)"
              >{{ step.label }}<OutlineIcon name="arrow" :size="17"
            /></RouterLink>
          </div>
        </footer>
      </div>
    </dialog>
  </section>
</template>
