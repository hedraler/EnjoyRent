<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Post } from '../journey'
import { money } from '../types'
import { hasViewed } from '../browsing'
import UserAvatar from './UserAvatar.vue'
type CardPost = Pick<
  Post,
  | 'title'
  | 'body'
  | 'photoFileIds'
  | 'authorUserId'
  | 'authorUsername'
  | 'cooperationId'
  | 'cardActive'
  | 'province'
  | 'city'
  | 'district'
> &
  Partial<Pick<Post, 'id' | 'propertyId' | 'monthlyRentFen' | 'postViewed' | 'propertyViewed'>>
const props = defineProps<{ post: CardPost; finding?: boolean }>()
const emit = defineEmits<{ open: [id: number] }>()
const coverId = computed(() => props.post.photoFileIds[0])
const failedCover = ref<number>()
const buttonAttrs = computed(() => {
  const { id, title } = props.post
  return id === undefined
    ? {}
    : {
        type: 'button',
        'aria-label': `阅读帖子：${title}`,
        'aria-haspopup': 'dialog',
        onClick: () => emit('open', id),
      }
})
const authorName = computed(() => props.post.authorUsername?.trim() || '未命名用户')
const region = computed(() => {
  const { province = '', city = '', district = '' } = props.post
  return [province, city === province ? '' : city, district].filter(Boolean).join('') || '地区待补充'
})
const read = computed(() => props.finding && (props.post.postViewed || hasViewed('posts', props.post.id)))
const homeRead = computed(
  () => props.finding && (props.post.propertyViewed || hasViewed('properties', props.post.propertyId)),
)
</script>
<template>
  <component
    :is="post.id === undefined ? 'article' : 'button'"
    v-bind="buttonAttrs"
    class="feed-card post-tile"
    :class="{ 'post-tile-viewed': read, 'post-tile-text': !coverId }"
  >
    <div v-if="coverId" class="feed-cover post-tile-cover">
      <img
        v-if="failedCover !== coverId"
        :key="coverId"
        :src="`/api/files/${coverId}/content`"
        :alt="post.title"
        loading="lazy"
        @error="failedCover = coverId"
      />
      <div v-else class="post-photo-fallback">图片暂不可用</div>
    </div>
    <div class="feed-card-copy post-tile-copy">
      <span class="feed-promotion">{{
        post.cooperationId ? `推广帖${post.cardActive ? '' : ' · 已结束'}` : '用户帖'
      }}</span>
      <h2>{{ post.title }}</h2>
      <p class="post-tile-excerpt">{{ post.body }}</p>
      <div class="post-tile-byline">
        <span class="post-tile-author">
          <UserAvatar :user-id="post.authorUserId" :name="authorName" :linked="false" />
          <span class="feed-author" :title="authorName">{{ authorName }}</span>
        </span>
        <span v-if="finding && post.monthlyRentFen" class="post-tile-rent"
          >¥{{ money(post.monthlyRentFen) }}<small>/月</small></span
        >
      </div>
      <div class="post-tile-footer">
        <span class="post-region" :title="region">{{ region }}</span>
        <span v-if="homeRead" class="post-property-viewed">浏览过此房</span>
      </div>
    </div>
  </component>
</template>
