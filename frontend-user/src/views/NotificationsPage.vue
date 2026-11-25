<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { post, request } from '../api'
import { localTime, type Page, type Property } from '../types'
import type { ActivityCategory, ActivityNotice, FollowState } from '../social'
import SupportPage from './SupportPage.vue'
import { refreshUnread } from '../unread'
import FollowButton from '../components/FollowButton.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import PropertyPostDialog from '../components/PropertyPostDialog.vue'

const tabs: { id: ActivityCategory; name: string }[] = [
  { id: 'comments', name: '评论' },
  { id: 'reactions', name: '赞和收藏' },
  { id: 'follows', name: '新增关注' },
]
const business = ref(false)
const initial = useRoute().query.category
const category = ref<ActivityCategory>(tabs.find((item) => item.id === initial)?.id ?? 'comments')
const result = ref<Page<ActivityNotice>>({ items: [], page: 1, size: 20, total: 0 })
const loading = ref(true),
  error = ref(''),
  actionError = ref('')
const scrollArea = ref<HTMLElement | null>(null)
const activeReply = ref<number | null>(null)
const drafts = ref<Record<number, string>>({})
const replyBusy = ref<number | null>(null),
  sent = ref<number | null>(null)
const selectedPost = ref<Property | null>(null),
  opening = ref<number | null>(null)
const failedPhotos = ref(new Set<number>())
const pending = new Map<number, { body: string; requestId: string; replyToCommentId: number }>()
let generation = 0,
  alive = true,
  attemptedPage = 1

/** 获取本人当前类别通知，页面切换后忽略迟到响应；后台刷新保留滚动及回复草稿。 */
async function load(page = 1, background = false) {
  const current = ++generation
  attemptedPage = page
  if (!background) {
    loading.value = true
    error.value = ''
  }
  try {
    const data = await request<Page<ActivityNotice>>(
      `/api/activity-notifications?category=${category.value}&page=${page}&size=20`,
    )
    if (!alive || current !== generation) return
    result.value = data
    error.value = ''
    if (!background) scrollArea.value?.scrollTo({ top: 0 })
  } catch (failure) {
    if (alive && current === generation) error.value = (failure as Error).message
  } finally {
    if (alive && current === generation) loading.value = false
  }
}
/** 三类通知切换时读取第一页，不把旧分类内容显示为新分类。 */
function switchTab(id: ActivityCategory) {
  category.value = id
  activeReply.value = null
  actionError.value = ''
  void load()
}
/** 方向键支持在栏目间切换，焦点与选中栏目保持一致。 */
function tabKeys(event: KeyboardEvent, index: number) {
  let next = index
  if (event.key === 'ArrowRight') next = (index + 1) % tabs.length
  else if (event.key === 'ArrowLeft') next = (index + tabs.length - 1) % tabs.length
  else if (event.key === 'Home') next = 0
  else if (event.key === 'End') next = tabs.length - 1
  else return
  event.preventDefault()
  switchTab(tabs[next]!.id)
  document.getElementById(`activity-tab-${tabs[next]!.id}`)?.focus()
}
/** 只在服务端确认后更新已读标记。 */
async function read(item: ActivityNotice) {
  if (item.readAt) return
  await post(`/api/activity-notifications/${item.id}/read`, {})
  void refreshUnread()
  if (alive) item.readAt = new Date().toISOString()
}
/** 展开对应评论的回复输入框，并把焦点移入输入区域。 */
async function reply(item: ActivityNotice) {
  activeReply.value = activeReply.value === item.id ? null : item.id
  actionError.value = ''
  await nextTick()
  document.getElementById(`activity-reply-${item.id}`)?.focus()
  try {
    await read(item)
  } catch (failure) {
    if (alive) actionError.value = (failure as Error).message
  }
}
/** 提交带真实父评论标识的回复，失败重试继续使用同一UUID，成功后才清空草稿。 */
async function sendReply(item: ActivityNotice) {
  const body = drafts.value[item.id]?.trim()
  if (!body || replyBusy.value !== null || !item.commentId || !item.propertyAvailable || item.commentDeleted)
    return
  const prior = pending.get(item.id)
  const input =
    prior?.body === body ? prior : { body, requestId: crypto.randomUUID(), replyToCommentId: item.commentId }
  pending.set(item.id, input)
  replyBusy.value = item.id
  actionError.value = ''
  try {
    await post(`/api/properties/${item.propertyId}/comments`, input)
    if (!alive) return
    drafts.value[item.id] = ''
    pending.delete(item.id)
    activeReply.value = null
    sent.value = item.id
  } catch (failure) {
    if (alive) actionError.value = (failure as Error).message
  } finally {
    if (alive) replyBusy.value = null
  }
}
/** 更新同一用户在当前列表所有记录的实时关系。 */
function updateRelationship(actorId: number, state: FollowState) {
  result.value.items.forEach((item) => {
    if (item.actor.userId === actorId) item.relationship = state
  })
}
/** 在通知页打开原房源浮窗，关闭后仍保留本页滚动位置。 */
async function openPost(item: ActivityNotice) {
  if (opening.value !== null || !item.propertyAvailable) return
  opening.value = item.id
  actionError.value = ''
  try {
    const property = await request<Property>(`/api/properties/${item.propertyId}`, {}, false)
    if (alive) selectedPost.value = property
    await read(item)
  } catch (failure) {
    if (alive) actionError.value = (failure as Error).message
  } finally {
    if (alive) opening.value = null
  }
}
/** 返回浏览器窗口时重新查询当前双方关系，历史通知不被当作现存关注关系。 */
function refreshOnFocus() {
  if (document.visibilityState === 'visible') void load(result.value.page, true)
}
onMounted(() => {
  void load()
  window.addEventListener('focus', refreshOnFocus)
})
onBeforeUnmount(() => {
  alive = false
  generation++
  window.removeEventListener('focus', refreshOnFocus)
})
</script>

<template>
  <section v-if="!business" class="activity-page" aria-labelledby="activity-heading">
    <h1 id="activity-heading" class="visually-hidden">通知</h1>
    <div class="activity-toolbar">
      <nav class="activity-tabs" role="tablist" aria-label="通知分类">
        <button
          v-for="(tab, index) in tabs"
          :id="`activity-tab-${tab.id}`"
          :key="tab.id"
          role="tab"
          :aria-selected="category === tab.id"
          :tabindex="category === tab.id ? 0 : -1"
          aria-controls="activity-panel"
          @click="switchTab(tab.id)"
          @keydown="tabKeys($event, index)"
        >
          {{ tab.name }}
        </button>
      </nav>
      <div class="activity-tools">
        <RouterLink to="/service">业务通知</RouterLink
        ><button aria-label="刷新通知" :disabled="loading" @click="load(result.page)">
          <OutlineIcon name="refresh" :size="18" />
        </button>
      </div>
    </div>
    <div
      id="activity-panel"
      ref="scrollArea"
      class="activity-scroll"
      role="tabpanel"
      :aria-labelledby="`activity-tab-${category}`"
      tabindex="0"
      :aria-busy="loading"
    >
      <div class="activity-list">
        <p v-if="actionError" class="alert" role="alert">{{ actionError }}</p>
        <div v-if="error" class="activity-state" role="alert">
          <p>{{ error }}</p>
          <button class="secondary" @click="load(attemptedPage)">重新加载通知</button>
        </div>
        <div v-else-if="loading" class="activity-state" role="status">正在读取通知…</div>
        <template v-else>
          <article v-for="item in result.items" :key="item.id" class="activity-row" :data-notice-id="item.id">
            <span
              class="activity-avatar"
              role="img"
              :aria-label="`${item.actor.displayName}的头像`"
              :style="{ '--avatar-hue': String((item.actor.userId * 47) % 360) }"
              >{{ item.actor.displayName.slice(0, 1) }}</span
            >
            <div class="activity-copy">
              <strong class="activity-name"
                >{{ item.actor.displayName
                }}<span v-if="!item.readAt" class="activity-unread" aria-label="未读"></span
              ></strong>
              <p class="activity-meta">
                <span>{{
                  item.kind === 'FOLLOW'
                    ? item.relationship.followsMe
                      ? '关注了你，期待你的回应'
                      : '曾关注过你'
                    : item.kind === 'LIKE'
                      ? '赞了你的房源'
                      : item.kind === 'FAVORITE'
                        ? '收藏了你的房源'
                        : item.reply
                          ? '回复了你的评论'
                          : '评论了你的房源'
                }}</span
                ><time :datetime="item.createdAt">{{ localTime(item.createdAt) }}</time>
              </p>
              <template v-if="item.kind === 'COMMENT'">
                <p
                  class="activity-body"
                  :class="{ 'is-unavailable': item.commentDeleted || !item.propertyAvailable }"
                >
                  {{
                    !item.propertyAvailable
                      ? '房源已下架或不可访问'
                      : item.commentDeleted
                        ? '该评论已删除'
                        : item.body
                  }}
                </p>
                <button
                  v-if="item.propertyAvailable && !item.commentDeleted"
                  class="activity-reply-button"
                  :aria-expanded="activeReply === item.id"
                  @click="reply(item)"
                >
                  <OutlineIcon name="message" :size="16" />回复
                </button>
                <form
                  v-if="activeReply === item.id && item.propertyAvailable && !item.commentDeleted"
                  class="activity-reply-form"
                  @submit.prevent="sendReply(item)"
                >
                  <label class="visually-hidden" :for="`activity-reply-${item.id}`"
                    >回复{{ item.actor.displayName }}</label
                  >
                  <textarea
                    :id="`activity-reply-${item.id}`"
                    v-model="drafts[item.id]"
                    :placeholder="`回复 ${item.actor.displayName}…`"
                    required
                    maxlength="1000"
                    rows="2"
                    :disabled="replyBusy === item.id"
                  ></textarea>
                  <div>
                    <button
                      type="button"
                      class="text-button"
                      :disabled="replyBusy === item.id"
                      @click="activeReply = null"
                    >
                      取消</button
                    ><button class="activity-send" :disabled="replyBusy !== null || !drafts[item.id]?.trim()">
                      {{ replyBusy === item.id ? '发送中…' : '发送回复' }}
                    </button>
                  </div>
                </form>
                <p v-if="sent === item.id" class="activity-success" role="status">回复已发送</p>
              </template>
              <p
                v-else-if="item.kind !== 'FOLLOW' && !item.propertyAvailable"
                class="activity-body is-unavailable"
              >
                房源已下架或不可访问
              </p>
            </div>
            <FollowButton
              v-if="item.kind === 'FOLLOW'"
              :user-id="item.actor.userId"
              :initial="item.relationship"
              @change="updateRelationship(item.actor.userId, $event)"
            />
            <button
              v-else
              class="activity-thumbnail"
              :aria-label="
                item.propertyAvailable ? `查看帖子：${item.propertyTitle || '房源'}` : '房源不可访问'
              "
              :disabled="!item.propertyAvailable || opening !== null"
              @click="openPost(item)"
            >
              <img
                v-if="item.photoFileId && !failedPhotos.has(item.photoFileId)"
                :src="`/api/files/${item.photoFileId}/content`"
                :alt="`${item.propertyTitle || '房源'}的第一张图片`"
                @error="failedPhotos.add(item.photoFileId!)"
              />
              <OutlineIcon v-else name="home" :size="24" />
            </button>
          </article>
          <div v-if="!result.items.length" class="activity-state">
            <OutlineIcon
              :name="category === 'comments' ? 'message' : category === 'reactions' ? 'heart' : 'user'"
              :size="34"
            />
            <h2>
              {{
                category === 'comments'
                  ? '还没有新的评论'
                  : category === 'reactions'
                    ? '还没有新的赞和收藏'
                    : '还没有新增关注'
              }}
            </h2>
            <p>有新的互动时，会在这里告诉你。</p>
          </div>
          <PaginationBar :page="result.page" :size="result.size" :total="result.total" @change="load" />
        </template>
      </div>
    </div>
    <PropertyPostDialog
      v-if="selectedPost"
      :key="selectedPost.id"
      :property="selectedPost"
      @close="selectedPost = null"
    />
  </section>
  <section v-else class="business-notifications">
    <div class="activity-toolbar">
      <strong>业务通知</strong><button class="text-button" @click="business = false">返回互动通知</button>
    </div>
    <SupportPage initial-tab="notifications" notifications-only />
  </section>
</template>
