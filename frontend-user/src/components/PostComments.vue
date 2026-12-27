<script setup lang="ts">
import '../property-post.css'
import '../post-comments.css'
import '../post-share.css'
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { post, request, user } from '../api'
import { emptyComments, type PropertyComment } from '../property-post'
import { localTime, type Page } from '../types'
import UserAvatar from './UserAvatar.vue'
import OutlineIcon from './OutlineIcon.vue'
const props = defineProps<{ endpoint: string; redirect: string; authorId?: number; disabled?: boolean }>()
const emit = defineEmits<{ count: [value: number] }>()
const router = useRouter()
const comments = ref(emptyComments()),
  loading = ref(false),
  acting = ref(false),
  loadError = ref(''),
  actionError = ref(''),
  draft = ref(''),
  reply = ref<PropertyComment | null>(null),
  composer = ref<HTMLTextAreaElement | null>(null),
  reading = ref<HTMLElement | null>(null)
let alive = true
let attemptedPage = 1
let pending: { body: string; replyToCommentId: number | null; requestId: string } | null = null
const expanded = ref(new Set<number>())
/** 已加载评论按根评论归组，楼中楼默认展示一条并支持展开。 */
const threads = computed(() => {
  const all = comments.value.items,
    ids = new Set(all.map((item) => item.id)),
    items: PropertyComment[] = []
  const after = new Map<number, { root: number; count: number; expanded: boolean }>()
  for (const root of all.filter((item) => !item.replyToCommentId || !ids.has(item.replyToCommentId))) {
    const descendants: PropertyComment[] = [],
      found = new Set([root.id])
    for (const item of all)
      if (item.replyToCommentId && found.has(item.replyToCommentId)) {
        descendants.push(item)
        found.add(item.id)
      }
    const open = expanded.value.has(root.id),
      visible = open ? descendants : descendants.slice(0, 1)
    items.push(root, ...visible)
    if (descendants.length > 1)
      after.set(visible.at(-1)?.id ?? root.id, {
        root: root.id,
        count: descendants.length - visible.length,
        expanded: open,
      })
  }
  return { items, after }
})
function expand(root: number) {
  const value = new Set(expanded.value)
  if (value.has(root)) value.delete(root)
  else value.add(root)
  expanded.value = value
}
/** 公开分页读取评论；登录时附带认证，以取得当前账号的点赞状态。 */
async function load(page = 1) {
  if (loading.value || acting.value) return
  loading.value = true
  attemptedPage = page
  loadError.value = ''
  try {
    const value = await request<Page<PropertyComment>>(
      `${props.endpoint}/comments?page=${page}&size=20`,
      {},
      Boolean(user.value),
    )
    if (!alive) return
    const items = page === 1 ? value.items : [...comments.value.items, ...value.items]
    comments.value = {
      ...value,
      items: [...new Map(items.map((item) => [item.id, item])).values()].sort((a, b) => a.id - b.id),
    }
    emit('count', value.total)
  } catch (e) {
    if (alive) loadError.value = (e as Error).message
  } finally {
    if (alive) loading.value = false
  }
}
function signedIn() {
  if (user.value) return true
  void router.push({ path: '/login', query: { redirect: props.redirect } })
  return false
}
/** 点击评论或回复后定位输入框，回复携带目标评论的真实ID。 */
async function focus(target: PropertyComment | null = null) {
  if (props.disabled || !signedIn()) return
  reply.value = target
  await nextTick()
  composer.value?.focus({ preventScroll: true })
  composer.value?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
}
/** 重试复用UUID，只有服务端成功后清空草稿，回复目标改变时生成新请求。 */
async function send() {
  const body = draft.value.trim(),
    target = reply.value?.id ?? null
  if (!body || acting.value || loading.value || props.disabled || !signedIn()) return
  if (!pending || pending.body !== body || pending.replyToCommentId !== target)
    pending = { body, replyToCommentId: target, requestId: crypto.randomUUID() }
  acting.value = true
  actionError.value = ''
  try {
    const value = await post<PropertyComment>(`${props.endpoint}/comments`, pending)
    if (!alive) return
    if (!comments.value.items.some((item) => item.id === value.id)) {
      comments.value.items.push(value)
      comments.value.total++
      emit('count', comments.value.total)
    }
    pending = null
    if (target) {
      let root = comments.value.items.find((item) => item.id === target)
      while (root?.replyToCommentId) {
        const parent = comments.value.items.find((item) => item.id === root!.replyToCommentId)
        if (!parent) break
        root = parent
      }
      if (root) expanded.value = new Set([...expanded.value, root.id])
    }
    draft.value = ''
    reply.value = null
    await nextTick()
    reading.value?.scrollTo({ top: reading.value.scrollHeight, behavior: 'smooth' })
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    if (alive) acting.value = false
  }
}
/** 点赞显式设置关系，使用服务端返回的计数，失败时不虚增。 */
async function like(item: PropertyComment) {
  if (acting.value || props.disabled || !signedIn()) return
  acting.value = true
  actionError.value = ''
  try {
    const value = await request<PropertyComment>(`${props.endpoint}/comments/${item.id}/like`, {
      method: item.liked ? 'DELETE' : 'PUT',
    })
    if (alive) comments.value.items = comments.value.items.map((row) => (row.id === value.id ? value : row))
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    if (alive) acting.value = false
  }
}
async function remove(item: PropertyComment) {
  if (acting.value || props.disabled || !signedIn()) return
  acting.value = true
  actionError.value = ''
  try {
    await request(`${props.endpoint}/comments/${item.id}`, { method: 'DELETE' })
    if (!alive) return
    comments.value.items = comments.value.items
      .filter((row) => row.id !== item.id)
      .map((row) => (row.replyToCommentId === item.id ? { ...row, replyToUsername: null } : row))
    comments.value.total = Math.max(0, comments.value.total - 1)
    emit('count', comments.value.total)
    if (reply.value?.id === item.id) reply.value = null
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    if (alive) acting.value = false
  }
}
defineExpose({ focus })
onMounted(() => load())
onBeforeUnmount(() => {
  alive = false
})
</script>
<template>
  <div class="post-discussion">
    <div ref="reading" class="post-discussion-reading post-reading" tabindex="0" aria-label="帖子正文和评论">
      <slot />
      <section class="post-discussion-comments" aria-label="评论区" :aria-busy="loading">
        <h3>{{ loading && !comments.items.length ? '正在加载评论…' : `共 ${comments.total} 条评论` }}</h3>
        <article
          v-for="item in threads.items"
          :key="item.id"
          class="discussion-comment post-comment"
          :class="{ 'is-reply': item.replyToCommentId }"
        >
          <UserAvatar :user-id="item.author.userId" :name="item.author.username || item.author.displayName" :photo-file-id="item.author.avatarFileId" />
          <div class="discussion-comment-copy">
            <div class="discussion-comment-byline">
              <RouterLink :to="`/users/${item.author.userId}`">{{
                item.author.username || item.author.displayName
              }}</RouterLink
              ><span v-if="item.author.userId === authorId" class="post-author-tag">作者</span>
            </div>
            <p>
              <span v-if="item.replyToCommentId" class="discussion-reply-target"
                >回复 {{ item.replyToUsername ? `@${item.replyToUsername}` : '已删除的评论' }}：</span
              >{{ item.body }}
            </p>
            <div class="discussion-comment-actions">
              <time>{{ localTime(item.createdAt) }}</time
              ><button
                :disabled="acting || disabled"
                :aria-label="`回复${item.author.username || item.author.displayName}的评论`"
                @click="focus(item)"
              >
                <OutlineIcon name="comment" :size="15" />回复</button
              ><button
                v-if="user?.id === item.author.userId"
                :disabled="acting || disabled"
                :aria-label="`删除评论：${item.body}`"
                @click="remove(item)"
              >
                删除</button
              ><button
                class="discussion-like"
                :disabled="acting || disabled"
                :aria-pressed="item.liked ?? false"
                :aria-label="`${item.liked ? '取消点赞' : '点赞'}评论：${item.body}`"
                @click="like(item)"
              >
                <OutlineIcon name="heart" :size="16" /><span>{{ item.likeCount ?? 0 }}</span>
              </button>
            </div>
            <button
              v-if="threads.after.has(item.id)"
              class="discussion-expand"
              @click="expand(threads.after.get(item.id)!.root)"
            >
              {{
                threads.after.get(item.id)!.expanded
                  ? '收起回复'
                  : `展开 ${threads.after.get(item.id)!.count} 条回复`
              }}
            </button>
          </div>
        </article>
        <div v-if="loadError" role="alert" class="post-load-error">
          <p>{{ loadError }}</p>
          <button @click="load(attemptedPage)">重试加载评论</button>
        </div>
        <p v-else-if="!loading && !comments.items.length" class="post-comments-empty">
          还没有评论，来分享你的想法吧。
        </p>
        <button
          v-if="comments.items.length < comments.total && !loadError"
          class="post-more-comments"
          :disabled="loading || acting"
          @click="load(comments.page + 1)"
        >
          {{ loading ? '正在加载…' : '加载更多评论' }}
        </button>
      </section>
    </div>
    <div class="discussion-compose-area">
      <p v-if="actionError" role="alert" class="post-action-error">{{ actionError }}</p>
      <div v-if="reply" class="discussion-replying">
        回复 @{{ reply.author.username || reply.author.displayName
        }}<button aria-label="取消回复" @click="reply = null">取消</button>
      </div>
      <div class="discussion-compose-row">
        <form class="discussion-composer" @submit.prevent="send">
          <UserAvatar
            v-if="$slots.actions && user"
            class="discussion-viewer-avatar"
            :user-id="user.id"
            :name="user.username"
          />
          <textarea
            ref="composer"
            v-model="draft"
            aria-label="评论内容"
            :placeholder="user ? (reply ? '写下你的回复…' : '说点什么…') : '登录后参与讨论…'"
            :readonly="!user"
            :disabled="acting || disabled"
            maxlength="1000"
            rows="1"
            @click="!user && signedIn()"
            @keydown.enter="!user && signedIn()"
          ></textarea
          ><button
            v-if="draft.trim()"
            aria-label="发布评论"
            :disabled="acting || loading || disabled || !draft.trim()"
          >
            <OutlineIcon name="send" :size="18" />{{ acting ? '发送中' : '发送' }}
          </button>
        </form>
        <div v-if="$slots.actions" class="discussion-footer-actions"><slot name="actions" /></div>
      </div>
    </div>
  </div>
</template>
