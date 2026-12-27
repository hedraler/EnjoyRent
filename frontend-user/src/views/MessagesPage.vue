<script setup lang="ts">
import '../messages.css'
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { readConversation, refreshUnread } from '../unread'
import { hasRole, user } from '../api'
import { localTime, type Page } from '../types'
import { emptyPage } from '../journey'
import {
  ConversationSocket,
  type Conversation,
  type ChatContext,
  type ConversationEvent,
  type ConversationMessage,
  type ConnectionState,
} from '../conversations'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import SharedPostCard from '../components/SharedPostCard.vue'

import { chatRequest, chatSession, workspaceOf, workspacePath, type OutgoingMessage } from '../chat-workspace'
const workspace = workspaceOf(useRoute())
const session = chatSession(workspace)
function sourceName(c: ChatContext) {
  return { PROPERTY: '房源', POST: '帖子', COOPERATION: '推广合作' }[c.type] + ' #' + c.id
}
const conversations = ref(emptyPage<Conversation>())
const route = useRoute(),
  entryError = ref('')
const messages = ref(emptyPage<ConversationMessage>())
const selected = ref<Conversation | null>(null)
const listBusy = ref(true),
  messageBusy = ref(false)
const listError = ref(''),
  messageError = ref(''),
  socketError = ref('')
const connectionState = ref<ConnectionState>('offline')
const drafts = session.drafts
const outgoing = computed({
  get: () => session.outgoing,
  set: (rows: OutgoingMessage[]) => {
    session.outgoing = rows
  },
})
const timeline = ref<HTMLElement | null>(null),
  composer = ref<HTMLTextAreaElement | null>(null)
const nearBottom = ref(true),
  newerMessages = ref(false)
const unread = ref(new Set<number>())
const liveMessages = new Map<number, ConversationMessage>()
const knownMessages = new Set<number>()
const previews = new Map<number, ConversationMessage>()
let listSequence = 0,
  messageSequence = 0,
  listAttempt = 1,
  messageAttempt = 1,
  mounted = false
const connectionNames: Record<ConnectionState, string> = {
  connecting: '正在连接…',
  connected: '已连接',
  reconnecting: '连接中断，正在重连…',
  offline: '未连接',
}
const body = computed({
  get: () => (selected.value ? (drafts[selected.value.id] ?? '') : ''),
  set: (value: string) => {
    if (selected.value) drafts[selected.value.id] = value
  },
})
const canSend = computed(() =>
  Boolean(selected.value && body.value.trim() && !messageBusy.value && connectionState.value === 'connected'),
)
const visibleMessages = computed(() => [...messages.value.items].sort((a, b) => a.id - b.id))
const pendingMessages = computed(() =>
  outgoing.value.filter((item) => item.conversationId === selected.value?.id),
)
const socket = new ConversationSocket(
  {
    state: (state) => {
      connectionState.value = state
    },
    ready: () => {
      socketError.value = ''
      void syncConversations()
    },
    event: receiveConversationEvent,
    error: (message) => {
      socketError.value = message
    },
  },
  workspace,
)

/** 旧接口或未设置昵称时仍使用明确的账号占位，避免虚构联系人资料。 */
function displayName(conversation: Conversation) {
  return conversation.otherDisplayName || `用户 #${conversation.otherUserId}`
}
/** 会话列表时间保持紧凑，完整时间通过标题提供。 */
function listTime(value: string) {
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    month: 'numeric',
    day: 'numeric',
  }).format(new Date(value))
}
/** 缩略文字使用最近消息；没有消息时明确提示会话对应的上下文。 */
function preview(conversation: Conversation) {
  return conversation.lastMessage || '还没有消息，打个招呼吧'
}
/** HTTP补查时保留已通过WebSocket收到的更新摘要。 */
function withLivePreview(conversation: Conversation) {
  const message = previews.get(conversation.id)
  return message && (!conversation.lastMessageAt || message.createdAt >= conversation.lastMessageAt)
    ? { ...conversation, lastMessage: message.body, lastMessageAt: message.createdAt }
    : conversation
}
/** 分页读取本人会话，后台刷新不替换当前对话或草稿。 */
async function load(page = 1, background = false) {
  const sequence = ++listSequence
  listAttempt = page
  if (!background) {
    listBusy.value = true
    listError.value = ''
  }
  try {
    const result = await chatRequest<Page<Conversation>>(workspace, `/api/conversations?page=${page}`)
    if (!mounted || sequence !== listSequence) return
    conversations.value = { ...result, items: result.items.map(withLivePreview) }
    for (const item of result.items) {
      if (item.unread) unread.value.add(item.id)
      else unread.value.delete(item.id)
    }
    const current = conversations.value.items.find((item) => item.id === selected.value?.id)
    if (current) selected.value = current
    listError.value = ''
  } catch (failure) {
    if (mounted && sequence === listSequence) listError.value = (failure as Error).message
  } finally {
    if (mounted && sequence === listSequence) listBusy.value = false
  }
}
/** 重连后补查列表和当前最新页；历史页只提示有更新，不打断阅读。 */
async function syncConversations() {
  await load(conversations.value.page, true)
  if (!mounted || !selected.value) return
  if (messages.value.page === 1) await open(selected.value, 1, true)
  else newerMessages.value = true
}
/** 接收真实事件更新摘要和当前对话；确认与广播按消息编号去重。 */
function receiveConversationEvent(event: ConversationEvent) {
  if (!mounted) return
  if (event.type === 'INBOX_UPDATED') {
    void refreshUnread()
    return
  }
  if (event.type === 'SYNC_REQUIRED') {
    void syncConversations()
    void refreshUnread()
    return
  }
  if (event.type === 'CONVERSATION_READ') {
    void load(conversations.value.page, true)
    void refreshUnread()
    return
  }
  if (event.message && event.conversationId) {
    if (event.message.senderUserId === user.value?.id)
      outgoing.value = outgoing.value.filter(
        (item) => item.requestId !== event.requestId || item.conversationId !== event.conversationId,
      )
    const prior = previews.get(event.conversationId)
    if (!prior || event.message.id > prior.id) {
      previews.set(event.conversationId, event.message)
      if (previews.size > 100) previews.delete(previews.keys().next().value!)
      conversations.value.items = conversations.value.items.map(withLivePreview)
      if (conversations.value.page === 1)
        conversations.value.items.sort(
          (a, b) => (b.lastMessageAt ?? '').localeCompare(a.lastMessageAt ?? '') || b.id - a.id,
        )
    }
    if (selected.value?.id === event.conversationId) {
      mergeMessage(event.message)
      if (!document.hidden && messages.value.page === 1)
        void readConversation(event.conversationId, workspace, event.message.id)
    } else {
      // A delayed delivery can arrive after another tab has already read this conversation.
      void load(conversations.value.page, true)
      void refreshUnread()
    }
  }
  if (
    event.type === 'CONVERSATION_CREATED' ||
    (selected.value?.id === event.conversationId && !conversations.value.items.some((item) => item.id === event.conversationId))
  )
    void load(conversations.value.page, true)
}
/** 只在用户阅读底部时自动跟随新消息，历史阅读和输入焦点保持不变。 */
function mergeMessage(message: ConversationMessage) {
  if (knownMessages.has(message.id)) return
  knownMessages.add(message.id)
  if (messages.value.page !== 1) {
    newerMessages.value = true
    return
  }
  const follow = nearBottom.value
  liveMessages.set(message.id, message)
  if (liveMessages.size > 100) liveMessages.delete(Math.min(...liveMessages.keys()))
  messages.value = {
    ...messages.value,
    items: [...messages.value.items, message].sort((a, b) => b.id - a.id).slice(0, messages.value.size),
    total: messages.value.total + 1,
  }
  if (follow) void scrollToBottom()
  else newerMessages.value = true
}
function backToConversations() {
  const previous = selected.value?.id
  messageSequence++
  selected.value = null
  messageBusy.value = false
  messageError.value = ''
  messages.value = emptyPage<ConversationMessage>()
  void nextTick(() => document.querySelector<HTMLButtonElement>(`[data-conversation="${previous}"]`)?.focus())
}
/** 选择会话并读取有权限的消息，切换时各自保留草稿，忽略上一会话迟到响应。 */
async function open(conversation: Conversation, page = 1, background = false) {
  const sequence = ++messageSequence
  const changed = selected.value?.id !== conversation.id
  if (changed) {
    liveMessages.clear()
    knownMessages.clear()
    newerMessages.value = false
    nearBottom.value = true
  }
  selected.value = conversation
  messageAttempt = page
  messageError.value = ''
  if (!background) {
    messages.value = { ...emptyPage<ConversationMessage>(), page }
    messageBusy.value = true
  }
  const follow = changed || !background || nearBottom.value
  try {
    const result = await chatRequest<Page<ConversationMessage>>(
      workspace,
      `/api/conversations/${conversation.id}/messages?page=${page}`,
    )
    if (!mounted || sequence !== messageSequence || selected.value?.id !== conversation.id) return
    if (!document.hidden && page === 1 && result.items.length) {
      unread.value.delete(conversation.id)
      void readConversation(conversation.id, workspace, Math.max(...result.items.map(item => item.id)))
    }
    result.items.forEach((message) => knownMessages.add(message.id))
    if (page === 1) {
      const newest = Math.max(0, ...result.items.map((message) => message.id))
      const extra = [...liveMessages.values()].filter((message) => message.id > newest)
      messages.value = {
        ...result,
        items: [...result.items, ...extra].sort((a, b) => b.id - a.id).slice(0, result.size),
        total: result.total + extra.length,
      }
      newerMessages.value = false
    } else messages.value = result
    if (follow) await scrollToBottom()
  } catch (failure) {
    if (mounted && sequence === messageSequence) messageError.value = (failure as Error).message
  } finally {
    if (mounted && sequence === messageSequence) messageBusy.value = false
  }
}
/** 发送明确的纯文字消息，清空当前输入并保留独立的待确认气泡。 */
function send() {
  if (!canSend.value || !selected.value) return
  const item = reactive<OutgoingMessage>({
    requestId: crypto.randomUUID(),
    conversationId: selected.value.id,
    body: body.value.trim(),
    status: 'sending',
    error: '',
  })
  outgoing.value.push(item)
  body.value = ''
  void deliverMessage(item)
  void scrollToBottom()
  composer.value?.focus({ preventScroll: true })
}
/** 发送失败时保留原UUID、正文和目标会话；重试不会生成重复消息。 */
async function deliverMessage(item: OutgoingMessage) {
  if (item.status === 'sending' && !mounted) return
  item.status = 'sending'
  item.error = ''
  try {
    const saved = await socket.sendMessage(item.conversationId, item.body, item.requestId)
    if (!mounted) return
    if (selected.value?.id === item.conversationId) mergeMessage(saved)
    outgoing.value = outgoing.value.filter((entry) => entry.requestId !== item.requestId)
  } catch (failure) {
    if (mounted) {
      item.status = 'unconfirmed'
      item.error = (failure as Error).message
    }
  }
}
/** Enter发送、Shift+Enter换行；输入法选字确认不会误发送。 */
function composeKeys(event: KeyboardEvent) {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing || event.keyCode === 229) return
  event.preventDefault()
  send()
}
/** 在布局更新后滚动聊天区域，不移动侧栏或整个页面。 */
async function scrollToBottom() {
  await nextTick()
  if (mounted && timeline.value) {
    timeline.value.scrollTop = timeline.value.scrollHeight
    nearBottom.value = true
  }
}
/** 记录是否正在阅读历史，避免新消息抢走阅读位置。 */
function trackScroll() {
  const area = timeline.value
  if (area) nearBottom.value = area.scrollHeight - area.clientHeight - area.scrollTop < 72
}
/** 历史页先重新读取最新消息；最新页仅移到聊天底部。 */
function showLatest() {
  if (selected.value && messages.value.page !== 1) void open(selected.value)
  else {
    newerMessages.value = false
    void scrollToBottom()
  }
}
/** 对话间隔超过五分钟时显示完整时间分隔。 */
function showTime(index: number) {
  const current = visibleMessages.value[index],
    prior = visibleMessages.value[index - 1]
  return Boolean(
    current &&
      (!prior || new Date(current.createdAt).getTime() - new Date(prior.createdAt).getTime() >= 300000),
  )
}
watch(body, async () => {
  await nextTick()
  const area = composer.value
  if (area) {
    area.style.height = 'auto'
    area.style.height = `${Math.min(120, area.scrollHeight)}px`
  }
})
watch(
  () => user.value?.id,
  () => socket.stop(),
)
/** 主页私信按已授权会话ID进入，不依赖该会话出现在当前列表页，也不自动发送消息。 */
async function enter() {
  entryError.value = ''
  await load()
  const id = Number(route.query.conversation)
  if (!Number.isSafeInteger(id) || id <= 0 || !mounted || selected.value) return
  try {
    const target = await chatRequest<Conversation>(workspace, `/api/conversations/${id}`)
    if (mounted && !selected.value) await open(target)
  } catch (failure) {
    if (mounted) entryError.value = (failure as Error).message
  }
}
function visible() {
  if (!document.hidden) void syncConversations()
}
onMounted(() => {
  document.addEventListener('visibilitychange', visible)
  mounted = true
  void enter()
  socket.start()
})
onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', visible)
  for (const item of outgoing.value)
    if (item.status === 'sending') {
      item.status = 'unconfirmed'
      item.error = '消息待确认'
    }
  mounted = false
  listSequence++
  messageSequence++
  socket.stop()
})
</script>

<template>
  <section class="messages-page" aria-labelledby="messages-heading">
    <aside class="messages-rail" aria-label="咨询会话">
      <header class="messages-rail-heading">
        <h1 id="messages-heading">消息</h1>
        <button
          class="messages-icon-button"
          aria-label="刷新会话"
          :disabled="listBusy"
          @click="load(conversations.page)"
        >
          <OutlineIcon name="refresh" :size="18" />
        </button>
      </header>
      <div class="messages-conversations" tabindex="0" aria-label="会话列表" :aria-busy="listBusy">
        <div v-if="listError" class="messages-empty" role="alert">
          <p>{{ listError }}</p>
          <button class="text-button" @click="load(listAttempt)">重新加载会话</button>
        </div>
        <p v-else-if="listBusy" class="messages-empty" role="status">正在读取会话…</p>
        <template v-else>
          <button
            v-for="conversation in conversations.items"
            :key="conversation.id"
            class="messages-person"
            :data-conversation="conversation.id"
            :class="{ 'is-selected': selected?.id === conversation.id }"
            :aria-pressed="selected?.id === conversation.id"
            aria-label="查看留言"
            :title="`与${displayName(conversation)}的对话`"
            @click="open(conversation)"
          >
            <span
              class="messages-avatar"
              aria-hidden="true"
              :style="{ '--avatar-hue': String((conversation.otherUserId * 47) % 360) }"
              >{{ displayName(conversation).slice(0, 1) }}</span
            >
            <span class="messages-person-copy"
              ><span class="messages-person-top"
                ><strong
                  >{{ displayName(conversation) }}
                  <small v-if="conversation.other">{{
                    conversation.other.chatScope === 'OWNER' ? '房东' : '个人'
                  }}</small></strong
                ><time
                  v-if="conversation.lastMessageAt"
                  :datetime="conversation.lastMessageAt"
                  :title="localTime(conversation.lastMessageAt)"
                  >{{ listTime(conversation.lastMessageAt) }}</time
                ></span
              ><span class="messages-preview">{{ preview(conversation) }}</span></span
            >
            <span v-if="unread.has(conversation.id)" class="messages-unread" aria-label="有新消息"></span>
          </button>
          <div v-if="!conversations.items.length" class="messages-empty">
            <OutlineIcon name="message" :size="34" />
            <p>还没有会话</p>
            <span>在房源详情联系房东，聊聊你想住的家。</span><RouterLink to="/">去发现好房</RouterLink>
          </div>
          <PaginationBar
            :page="conversations.page"
            :size="conversations.size"
            :total="conversations.total"
            @change="load"
          />
        </template>
      </div>
    </aside>
    <section v-if="selected" class="messages-thread" :aria-label="`与${displayName(selected)}的对话`">
      <header class="messages-thread-heading">
        <button type="button" class="messages-icon-button messages-back" aria-label="返回会话列表" @click="backToConversations">
          <OutlineIcon name="previous" :size="21" />
        </button>
        <span
          class="messages-avatar messages-header-avatar"
          aria-hidden="true"
          :style="{ '--avatar-hue': String((selected.otherUserId * 47) % 360) }"
          >{{ displayName(selected).slice(0, 1) }}</span
        >
        <div class="messages-heading-copy">
          <h2>
            {{ displayName(selected) }}
            <small v-if="selected.other">{{ selected.other.chatScope === 'OWNER' ? '房东' : '个人' }}</small>
          </h2>
          <span
            v-if="selected.other?.hasCreatorRole || selected.other?.hasOwnerRole"
            class="messages-roles"
            aria-label="对方账号资格"
          >
            <span v-if="selected.other.hasCreatorRole">创作者</span>
            <span v-if="selected.other.hasOwnerRole">认证房东</span>
          </span>
          <span
            class="messages-connection"
            :class="{ connected: connectionState === 'connected' }"
            role="status"
            >{{ connectionNames[connectionState] }}</span
          >
        </div>
        <div class="messages-thread-tools">
          <RouterLink :to="workspacePath(workspace, '/users/' + selected.otherUserId)"
            >查看对方主页</RouterLink
          ><button
            class="messages-icon-button"
            aria-label="刷新留言"
            :disabled="messageBusy"
            @click="open(selected)"
          >
            <OutlineIcon name="refresh" :size="18" />
          </button>
        </div>
      </header>
      <div
        ref="timeline"
        class="messages-timeline"
        role="log"
        aria-label="聊天记录"
        aria-live="polite"
        aria-relevant="additions text"
        tabindex="0"
        @scroll="trackScroll"
      >
        <p v-if="socketError" class="messages-error" role="alert">{{ socketError }}</p>
        <div v-if="messageError" class="messages-empty" role="alert">
          <p>{{ messageError }}</p>
          <button class="text-button" @click="open(selected, messageAttempt)">重新加载留言</button>
        </div>
        <p v-if="messageBusy" class="messages-empty" role="status">正在读取留言…</p>
        <PaginationBar
          :page="messages.page"
          :size="messages.size"
          :total="messages.total"
          @change="open(selected!, $event)"
        />
        <template v-for="(message, index) in visibleMessages" :key="message.id">
          <time v-if="showTime(index)" class="messages-time-divider" :datetime="message.createdAt">{{
            localTime(message.createdAt)
          }}</time>
          <article
            class="messages-bubble-row"
            :class="{ mine: message.senderUserId === user?.id }"
            :aria-label="message.senderUserId === user?.id ? '我发送的消息' : '对方发送的消息'"
          >
            <span
              class="messages-avatar messages-bubble-avatar"
              aria-hidden="true"
              :style="{ '--avatar-hue': String((message.senderUserId * 47) % 360) }"
              >{{
                (message.senderUserId === user?.id ? user?.username : displayName(selected))?.slice(0, 1)
              }}</span
            >
            <div class="messages-bubble-copy">
              <SharedPostCard
                v-if="message.kind === 'POST_SHARE' && message.sharedPost"
                :card="message.sharedPost"
              />
              <p v-else class="messages-bubble">{{ message.body }}</p>
              <small v-if="message.context">{{ sourceName(message.context) }}</small>
              <time class="messages-bubble-time" :datetime="message.createdAt"
                >{{ localTime(message.createdAt)
                }}<span v-if="message.senderUserId === user?.id"> · 已发送</span></time
              >
            </div>
          </article>
        </template>
        <p v-if="!messageBusy && !messageError && !messages.items.length" class="messages-empty">
          还没有消息，向对方打个招呼吧。
        </p>
        <article v-for="item in pendingMessages" :key="item.requestId" class="messages-bubble-row mine">
          <span
            class="messages-avatar messages-bubble-avatar"
            aria-hidden="true"
            :style="{ '--avatar-hue': String(((user?.id ?? 0) * 47) % 360) }"
            >{{ user?.username.slice(0, 1) }}</span
          >
          <div class="messages-bubble-copy">
            <p class="messages-bubble">{{ item.body }}</p>
            <p class="messages-delivery" role="status">
              {{ item.status === 'sending' ? '发送中…' : item.error
              }}<button
                v-if="item.status === 'unconfirmed'"
                class="text-button"
                :disabled="connectionState !== 'connected'"
                @click="deliverMessage(item)"
              >
                重试发送
              </button>
            </p>
          </div>
        </article>
      </div>
      <div v-if="newerMessages" class="messages-new">
        <button @click="showLatest"><OutlineIcon name="chevron" :size="16" />有新留言，查看最新</button>
      </div>
      <footer class="messages-composer-wrap">
        <form class="messages-composer" @submit.prevent="send">
          <label class="visually-hidden" for="message-draft">文字留言</label>
          <textarea
            id="message-draft"
            ref="composer"
            v-model="body"
            placeholder="发消息…"
            required
            maxlength="1000"
            rows="1"
            @keydown="composeKeys"
          ></textarea>
          <button
            type="submit"
            class="messages-send"
            :disabled="!canSend"
            aria-label="发送"
            title="发送（Enter），Shift+Enter 换行"
          >
            <OutlineIcon name="send" :size="21" /><span>发送</span>
          </button>
        </form>
        <p class="messages-composer-hint">
          <span v-if="connectionState !== 'connected'">连接恢复后即可发送</span
          ><span v-else>Enter 发送 · Shift + Enter 换行</span><span>{{ body.length }} / 1000</span>
        </p>
      </footer>
    </section>
    <div v-else class="messages-welcome">
      <p v-if="entryError" class="messages-error" role="alert">
        {{ entryError }} <button class="text-button" @click="enter">重新打开会话</button>
        <RouterLink
          v-if="workspace !== 'OWNER' && hasRole('OWNER')"
          :to="{ path: '/owner/messages', query: route.query }"
          >用房东身份打开</RouterLink
        >
        <RouterLink v-else-if="workspace === 'OWNER'" :to="{ path: '/messages', query: route.query }"
          >用个人身份打开</RouterLink
        >
      </p>
      <OutlineIcon name="message" :size="52" />
      <h2>让一次交流，成为好生活的开始</h2>
      <p>选择左侧会话，聊聊房子，也聊聊生活。</p>
      <span
        class="messages-connection"
        :class="{ connected: connectionState === 'connected' }"
        role="status"
        >{{ connectionNames[connectionState] }}</span
      >
    </div>
  </section>
</template>
