<script setup lang="ts">
import ReportButton from './ReportButton.vue'
import ChatContactButton from "./ChatContactButton.vue"
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { workspaceOf, workspacePath } from '../chat-workspace'
import { useRoute, useRouter } from 'vue-router'
import { observeFavorites } from '../favorites'
import { request, user } from '../api'
import { recordClick } from '../promotion-clicks'
import type { Post } from '../journey'
import { localTime } from '../types'
import type { PublicAuthor } from '../property-post'
import type { PostSocial } from '../sharing'
import OutlineIcon from './OutlineIcon.vue'
import PostComments from './PostComments.vue'
import PostShare from './PostShare.vue'
import UserAvatar from './UserAvatar.vue'
import FollowButton from './FollowButton.vue'
import { rememberView, viewerScope } from '../browsing'
import { unitPath } from '../unit-details'
const props = defineProps<{ id: number }>()
const emit = defineEmits<{ returnToUnit: [] }>()
const route = useRoute()
const router = useRouter(),
  item = ref<Post | null>(null),
  author = ref<PublicAuthor | null>(null),
  social = ref<PostSocial | null>(null),
  error = ref(''),
  socialError = ref(''),
  busy = ref(false),
  notice = ref(''),
  photo = ref(0),
  count = ref(0),
  sharing = ref(false),
  shareAnchor = ref<HTMLButtonElement | null>(null),
  discussion = ref<InstanceType<typeof PostComments> | null>(null)
let alive = true
function login() {
  void router.push({ path: '/login', query: { redirect: `/posts/${props.id}` } })
}
async function loadSocial() {
  socialError.value = ''
  try {
    const value = await request<PostSocial>(`/api/posts/${props.id}/social`, {}, Boolean(user.value))
    if (alive) social.value = value
  } catch (e) {
    if (alive) socialError.value = (e as Error).message
  }
}
async function load() {
  const account = viewerScope()
  error.value = ''
  try {
    const data = await request<Post>(`/api/posts/${props.id}`, {}, false)
    if (!alive || account !== viewerScope()) return
    item.value = data
    void rememberView('posts', data.id, account)
    void loadSocial()
    const profile = await request<PublicAuthor>(`/api/users/${data.authorUserId}/profile`, {}, false).catch(
      () => null,
    )
    if (alive) author.value = profile
  } catch (e) {
    if (alive) error.value = (e as Error).message
  }
}
/** 点赞及收藏都使用服务器持久状态，失败不改变计数。 */
async function react(kind: 'like' | 'favorite') {
  if (!user.value) return login()
  if (!social.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (kind === 'like') {
      const value = await request<PostSocial>(`/api/posts/${props.id}/like`, {
        method: social.value.liked ? 'DELETE' : 'PUT',
      })
      if (alive) social.value = value
    } else {
      await request(`/api/favorites/${props.id}`, { method: social.value.favorited ? 'DELETE' : 'PUT' })
      if (alive) changed('posts', props.id)
      await loadSocial()
    }
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) busy.value = false
  }
}
/** 只有主动查看推广房源时记录触达；分享及评论不会创建推广来源。 */
async function card() {
  if (!user.value) return login()
  if (!item.value?.propertyId || !item.value.unitId || busy.value) return
  busy.value = true
  error.value = ''
  try {
    recordClick(props.id, item.value.unitId)
    if (!alive) return
    const target = unitPath(item.value.propertyId, item.value.unitId)
    if (route.fullPath === target) emit('returnToUnit')
    else await router.push(target)
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) busy.value = false
  }
}
function changePhoto(step: number) {
  const length = item.value?.photoFileIds.length ?? 0
  if (length) photo.value = (photo.value + step + length) % length
}
const changed = observeFavorites((kind,id) => {
  if (kind === 'posts' && props.id === id) void loadSocial()
})
onMounted(load)
onBeforeUnmount(() => {
  alive = false
})
</script>
<template>
  <div v-if="item" class="user-post-detail post-detail-v2">
    <div class="user-post-media">
      <img
        v-if="item.photoFileIds.length"
        :src="`/api/files/${item.photoFileIds[photo]}/content`"
        alt="帖子图片"
      />
      <div v-else class="feed-text-cover">
        <OutlineIcon name="file" :size="42" />
        <h2>{{ item.title }}</h2>
        <p>{{ item.body }}</p>
      </div>
      <span v-if="item.photoFileIds.length" class="post-image-count"
        >{{ photo + 1 }} / {{ item.photoFileIds.length }}</span
      >
      <template v-if="item.photoFileIds.length > 1"
        ><button class="post-image-arrow previous" aria-label="上一张图片" @click="changePhoto(-1)">
          <OutlineIcon name="previous" :size="22" /></button
        ><button class="post-image-arrow next" aria-label="下一张图片" @click="changePhoto(1)">
          <OutlineIcon name="next" :size="22" />
        </button>
        <div class="post-image-dots">
          <button
            v-for="(file, index) in item.photoFileIds"
            :key="file"
            :aria-label="`查看第${index + 1}张图片`"
            :aria-pressed="photo === index"
            @click="photo = index"
          ></button></div
      ></template>
    </div>
    <div class="user-post-copy">
      <header>
        <UserAvatar
          :user-id="item.authorUserId"
          :photo-file-id="author?.avatarFileId"
          :name="author?.username || author?.displayName || `用户${item.authorUserId}`"
        /><RouterLink :to="workspacePath(workspaceOf(route), '/users/' + item.authorUserId)" class="post-author-name">{{
          author?.username || author?.displayName || `用户 #${item.authorUserId}`
        }}</RouterLink
        ><ChatContactButton v-if="user && user.id!==item.authorUserId" type="POST" :id="item.id" label="私信作者"/>
        <FollowButton v-if="user" :user-id="item.authorUserId" /><button
          v-else
          class="follow-button"
          @click="login"
        >
          关注
        </button>
      </header>
      <PostComments
        ref="discussion"
        :endpoint="`/api/posts/${id}`"
        :redirect="`/posts/${id}`"
        :author-id="item.authorUserId"
        @count="count = $event"
      >
        <template #default
          ><article class="community-post-article">
            <h1>{{ item.title }}</h1>
            <p class="description">{{ item.body }}</p>
            <button v-if="item.cardActive" class="post-housing-link" :disabled="busy" @click="card">
              查看关联好房 <OutlineIcon name="next" :size="15" />
            </button>
            <p v-else-if="item.cooperationId" class="muted">推广合作已结束，房源卡停止新推广。</p>
            <div class="post-meta">
              <time>{{ localTime(item.createdAt) }}</time
              ><span v-if="item.province || item.city">{{
                [item.province, item.city, item.district].filter(Boolean).join(' · ')
              }}</span
              ><span v-if="item.cooperationId" class="feed-promotion">合作推广</span>
              <ReportButton v-if="item.authorUserId !== user?.id" subject="POST" :id="item.id" :summary="item.title" />
            </div>
          </article></template
        >
        <template #actions
          ><button
            type="button"
            :aria-label="social?.liked ? '取消点赞帖子' : '点赞帖子'"
            :aria-pressed="social?.liked ?? false"
            :disabled="busy || !social"
            @click="react('like')"
          >
            <OutlineIcon name="heart" :size="24" /><span>{{ social?.likeCount ?? '—' }}</span></button
          ><button
            type="button"
            :aria-label="social?.favorited ? '取消收藏帖子' : '收藏帖子'"
            :aria-pressed="social?.favorited ?? false"
            :disabled="busy || !social"
            @click="react('favorite')"
          >
            <OutlineIcon name="star" :size="24" /><span>{{ social?.favoriteCount ?? '—' }}</span></button
          ><button type="button" aria-label="写评论" @click="discussion?.focus()">
            <OutlineIcon name="comment" :size="24" /><span>{{ count }}</span></button
          ><button
            ref="shareAnchor"
            type="button"
            aria-label="分享帖子"
            :aria-expanded="sharing"
            @click="sharing = !sharing"
          >
            <OutlineIcon name="share" :size="24" /></button
        ></template>
      </PostComments>
      <p v-if="error" role="alert" class="post-inline-error">{{ error }}</p>
      <p v-if="socialError" role="alert" class="post-inline-error">
        {{ socialError }}<button class="text-button" @click="loadSocial">重试互动信息</button>
      </p>
      <p v-if="notice" role="status" class="post-inline-notice">{{ notice }}</p>
    </div>
    <PostShare
      v-if="sharing"
      :item="item"
      :anchor="shareAnchor"
      @close="sharing = false"
      @sent="notice = `已分享至 ${$event} 个会话`"
    />
  </div>
  <div v-else class="browse-state">
    <p v-if="error" role="alert">{{ error }}</p>
    <p v-else role="status">正在读取帖子…</p>
    <button v-if="error" class="secondary" @click="load">重新加载帖子</button>
  </div>
</template>
