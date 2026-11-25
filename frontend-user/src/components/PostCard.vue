<script setup lang="ts">
import { computed, ref } from 'vue'
import type { Post } from '../journey'
import { money } from '../types'
import { hasViewed } from '../browsing'
const props = defineProps<{ post: Post; finding?: boolean }>()
defineEmits<{ open: [id: number] }>()
const failed = ref(false)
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
  <button
    class="feed-card post-tile"
    :class="{ 'post-tile-viewed': read, 'post-tile-text': !post.photoFileIds.length }"
    :aria-label="`阅读帖子：${post.title}`"
    aria-haspopup="dialog"
    @click="$emit('open', post.id)"
  >
    <div v-if="post.photoFileIds.length" class="feed-cover post-tile-cover">
      <img
        v-if="!failed"
        :src="`/api/files/${post.photoFileIds[0]}/content`"
        :alt="post.title"
        loading="lazy"
        @error="failed = true"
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
        <span class="feed-author">用户 #{{ post.authorUserId }}</span>
        <span v-if="finding && post.monthlyRentFen" class="post-tile-rent"
          >¥{{ money(post.monthlyRentFen) }}<small>/月</small></span
        >
      </div>
      <div class="post-tile-footer">
        <span class="post-region" :title="region">{{ region }}</span>
        <span v-if="homeRead" class="post-property-viewed">浏览过此房</span>
      </div>
    </div>
  </button>
</template>
