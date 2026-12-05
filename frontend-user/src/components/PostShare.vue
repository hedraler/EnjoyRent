<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { user } from '../api'
import { type Post, emptyPage } from '../journey'
import type { Page } from '../types'
import { chatRequest, workspaceOf } from '../chat-workspace'
import type { ShareRecipient } from '../sharing'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ item: Post; anchor: HTMLElement | null }>()
const emit = defineEmits<{ close: []; sent: [count: number] }>()
const router = useRouter(),
  workspace = workspaceOf(useRoute())
const mode = ref<'quick' | 'picker' | 'qr'>('quick'),
  quick = ref<ShareRecipient[]>([]),
  recent = ref(emptyPage<ShareRecipient>()),
  selected = ref(new Map<number, ShareRecipient>()),
  note = ref(''),
  q = ref(''),
  applied = ref(''),
  busy = ref(false),
  sending = ref(false),
  error = ref(''),
  notice = ref(''),
  qr = ref(''),
  popup = ref<HTMLElement | null>(null),
  drawer = ref<HTMLDialogElement | null>(null),
  position = ref({ left: '0px', top: '0px' })
const shareUrl = computed(() => new URL(`/posts/${props.item.id}`, location.origin).href)
let alive = true,
  run = 0
let pending: { signature: string; requestId: string } | null = null
const selectedUsers = computed(() => [...selected.value.values()])
function name(person: ShareRecipient) {
  return (person.displayName || person.username) + (person.chatScope === 'OWNER' ? ' · 房东' : ' · 个人')
}
/** 小浮窗向按钮上方展开，不改变帖子图片和正文的尺寸。 */
async function place() {
  await nextTick()
  const box = props.anchor?.getBoundingClientRect(),
    panel = popup.value?.getBoundingClientRect()
  if (!box || !panel) return
  position.value = {
    left: `${Math.max(16, Math.min(box.right - panel.width, innerWidth - panel.width - 16))}px`,
    top: `${Math.max(16, Math.min(box.top - panel.height - 12, innerHeight - panel.height - 16))}px`,
  }
}
/** 快捷面板展示当前身份最近有消息的 11 条会话。 */
async function loadQuick() {
  if (!user.value) {
    await place()
    return
  }
  busy.value = true
  error.value = ''
  try {
    const value = await chatRequest<Page<ShareRecipient>>(
      workspace,
      '/api/me/share-recipients?page=1&size=11',
    )
    if (alive) quick.value = value.items
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) {
      busy.value = false
      await place()
    }
  }
}
async function load(page = 1, keyword = applied.value) {
  const current = ++run
  busy.value = true
  error.value = ''
  try {
    const value = await chatRequest<Page<ShareRecipient>>(
      workspace,
      `/api/me/share-recipients?page=${page}&size=20&q=${encodeURIComponent(keyword)}`,
    )
    if (alive && current === run) {
      recent.value = {
        ...value,
        items:
          page === 1
            ? value.items
            : [
                ...new Map(
                  [...recent.value.items, ...value.items].map((person) => [person.conversationId, person]),
                ).values(),
              ],
      }
      applied.value = keyword
    }
  } catch (e) {
    if (alive && current === run) error.value = (e as Error).message
  } finally {
    if (alive && current === run) busy.value = false
  }
}
function toggle(person: ShareRecipient) {
  if (sending.value) return
  const value = new Map(selected.value)
  if (value.has(person.conversationId)) value.delete(person.conversationId)
  else if (value.size < 50) value.set(person.conversationId, person)
  else {
    error.value = '一次最多选择 50 个会话'
    return
  }
  selected.value = value
}
async function picker(person?: ShareRecipient) {
  if (!user.value) {
    await router.push({ path: '/login', query: { redirect: `/posts/${props.item.id}` } })
    return
  }
  if (person) selected.value = new Map([[person.conversationId, person]])
  mode.value = 'picker'
  error.value = ''
  await nextTick()
  drawer.value?.showModal()
  await load()
}
/** 复制和扫码只分享公开帖子URL，不包含令牌或聊天账号信息。 */
async function copy() {
  error.value = ''
  notice.value = ''
  try {
    await navigator.clipboard.writeText(shareUrl.value)
    if (alive) notice.value = '链接已复制'
  } catch {
    if (alive) notice.value = '请选中下方链接复制'
  }
}
async function showQr() {
  mode.value = 'qr'
  error.value = ''
  await nextTick()
  drawer.value?.showModal()
  try {
    const QRCode = await import('qrcode')
    const data = await QRCode.toDataURL(shareUrl.value, { width: 260, margin: 2, errorCorrectionLevel: 'M' })
    if (alive) qr.value = data
  } catch {
    if (alive) error.value = '二维码生成失败，请重试'
  }
}
/** 分享确认后才发请求，重试复用相同批次UUID；附言由后端独立保存为第二条消息。 */
async function send() {
  if (sending.value || !selected.value.size) return
  const conversationIds = [...selected.value.keys()].sort((a, b) => a - b),
    text = note.value.trim()
  const signature = JSON.stringify({ conversationIds, note: text })
  if (!pending || pending.signature !== signature) pending = { signature, requestId: crypto.randomUUID() }
  sending.value = true
  error.value = ''
  try {
    await chatRequest(workspace, `/api/posts/${props.item.id}/shares`, {
      conversationIds,
      note: text,
      requestId: pending.requestId,
    })
    if (alive) {
      emit('sent', conversationIds.length)
      emit('close')
    }
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) sending.value = false
  }
}
function close() {
  if (!sending.value) emit('close')
}
function outside(event: Event) {
  if (
    mode.value === 'quick' &&
    !popup.value?.contains(event.target as Node) &&
    !props.anchor?.contains(event.target as Node)
  )
    close()
}
function escape(event: KeyboardEvent) {
  if (event.key === 'Escape' && mode.value === 'quick') {
    event.preventDefault()
    event.stopPropagation()
    close()
  }
}
onMounted(() => {
  void loadQuick()
  void place()
  document.addEventListener('pointerdown', outside)
  document.addEventListener('keydown', escape, true)
})
onBeforeUnmount(() => {
  alive = false
  run++
  drawer.value?.close()
  document.removeEventListener('pointerdown', outside)
  document.removeEventListener('keydown', escape, true)
  props.anchor?.focus()
})
</script>
<template>
  <section
    v-if="mode === 'quick'"
    ref="popup"
    class="post-share-popup"
    role="dialog"
    aria-label="分享到"
    :style="position"
  >
    <header>
      <h2>分享到</h2>
      <button aria-label="关闭分享" @click="close"><OutlineIcon name="close" :size="18" /></button>
    </header>
    <p v-if="!user" class="share-state">登录后可分享给最近聊天的朋友。</p>
    <p v-if="busy" class="share-state" role="status">正在读取最近聊天…</p>
    <div v-else class="share-quick-grid">
      <button
        v-for="person in quick"
        :key="person.conversationId"
        class="share-person"
        :aria-label="`分享给${name(person)}`"
        @click="picker(person)"
      >
        <span class="share-avatar" :style="{ '--avatar-hue': String((person.userId * 47) % 360) }">{{
          name(person).slice(0, 1)
        }}</span
        ><span>{{ name(person) }}</span></button
      ><button class="share-person" aria-label="查看更多分享用户" @click="picker()">
        <span class="share-avatar share-more">···</span><span>查看更多</span>
      </button>
    </div>
    <p v-if="error" class="share-state" role="alert">{{ error }}<button @click="loadQuick">重试</button></p>
    <div class="share-methods">
      <button @click="picker()">
        <span><OutlineIcon name="send" :size="24" /></span>私信好友</button
      ><button @click="copy">
        <span><OutlineIcon name="link" :size="24" /></span>复制链接</button
      ><button @click="showQr">
        <span><OutlineIcon name="qr" :size="24" /></span>扫码分享
      </button>
    </div>
    <p v-if="notice" class="share-state" role="status">
      {{ notice
      }}<input
        :value="shareUrl"
        readonly
        aria-label="帖子分享链接"
        @focus="($event.target as HTMLInputElement).select()"
      />
    </p>
  </section>
  <dialog
    v-else
    ref="drawer"
    class="share-picker-dialog"
    :aria-label="mode === 'qr' ? '扫码分享' : '选择分享用户'"
    @cancel.prevent="close"
  >
    <header class="share-picker-header">
      <h2>{{ mode === 'qr' ? '扫码分享' : '分享到' }}</h2>
      <button aria-label="关闭分享" :disabled="sending" @click="close">
        <OutlineIcon name="close" :size="22" />
      </button>
    </header>
    <template v-if="mode === 'qr'"
      ><div class="share-qr">
        <img v-if="qr" :src="qr" alt="帖子分享二维码" />
        <p>扫码查看这篇帖子</p>
        <input :value="shareUrl" readonly aria-label="帖子分享链接" />
      </div>
      <p v-if="error" role="alert">{{ error }}<button @click="showQr">重试</button></p></template
    >
    <template v-else>
      <section class="share-fast-row" aria-label="快捷分享">
        <h3>快捷分享</h3>
        <div>
          <button
            v-for="person in quick.slice(0, 8)"
            :key="person.conversationId"
            class="share-person"
            :class="{ selected: selected.has(person.conversationId) }"
            :aria-label="`选择${name(person)}`"
            :aria-pressed="selected.has(person.conversationId)"
            :disabled="sending"
            @click="toggle(person)"
          >
            <span class="share-avatar" :style="{ '--avatar-hue': String((person.userId * 47) % 360) }"
              >{{ name(person).slice(0, 1) }}<i v-if="selected.has(person.conversationId)">✓</i></span
            ><span>{{ name(person) }}</span>
          </button>
        </div>
      </section>
      <form class="share-search" role="search" aria-label="搜索最近聊天" @submit.prevent="load(1, q.trim())">
        <input
          v-model="q"
          placeholder="搜索最近聊天的用户"
          maxlength="100"
          aria-label="搜索分享用户"
          :disabled="sending"
        /><button :disabled="busy || sending">搜索</button>
      </form>
      <div class="share-recipient-list" aria-label="最近聊天">
        <h3>最近聊天</h3>
        <label v-for="person in recent.items" :key="person.conversationId" class="share-recipient"
          ><input
            type="checkbox"
            :checked="selected.has(person.conversationId)"
            :aria-label="`选择${name(person)}`"
            :disabled="sending"
            @change="toggle(person)"
          /><span class="share-avatar" :style="{ '--avatar-hue': String((person.userId * 47) % 360) }">{{
            name(person).slice(0, 1)
          }}</span
          ><span>{{ name(person) }}</span></label
        >
        <p v-if="!busy && !recent.items.length" class="share-state">
          {{ applied ? '没有匹配的聊天用户' : '暂无聊天记录，先与朋友聊聊吧。' }}
        </p>
        <button
          v-if="recent.items.length < recent.total"
          class="text-button"
          :disabled="busy || sending"
          @click="load(recent.page + 1)"
        >
          加载更多用户
        </button>
        <p v-if="busy" class="share-state" role="status">正在读取…</p>
      </div>
      <p v-if="error" class="share-state" role="alert">{{ error }}</p>
      <footer v-if="selected.size" class="share-compose">
        <div class="share-selected">
          <span>发送给：</span
          ><button
            v-for="person in selectedUsers"
            :key="person.conversationId"
            :aria-label="`取消选择${name(person)}`"
            :disabled="sending"
            @click="toggle(person)"
          >
            <span class="share-avatar" :style="{ '--avatar-hue': String((person.userId * 47) % 360) }">{{
              name(person).slice(0, 1)
            }}</span></button
          ><span>{{ selected.size }} 个会话</span>
        </div>
        <div class="share-note">
          <textarea
            v-model="note"
            aria-label="分享附言"
            maxlength="1000"
            :disabled="sending"
            placeholder="跟朋友说点什么吧…（选填，将单独发送）"
          ></textarea>
          <div class="share-mini-preview">
            <img
              v-if="item.photoFileIds.length"
              :src="`/api/files/${item.photoFileIds[0]}/content`"
              alt="待分享帖子首图"
            />
            <p v-else>{{ item.body }}</p>
          </div>
        </div>
        <button class="share-submit" :disabled="sending" @click="send">
          {{ sending ? '正在发送…' : '发送' }}
        </button>
      </footer>
    </template>
  </dialog>
</template>
