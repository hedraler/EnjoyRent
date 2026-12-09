<script setup lang="ts">
import { ref } from 'vue'
import type { HomePost } from '../user-home'
import UserAvatar from './UserAvatar.vue'
import OutlineIcon from './OutlineIcon.vue'
defineProps<{ item: HomePost; own?: boolean; busy?: boolean }>()
defineEmits<{ open: [id: number]; like: [item: HomePost]; hide: [item: HomePost] }>()
const failed = ref(false)
</script>
<template>
  <article class="profile-post-card">
    <button
      class="profile-post-open"
      :disabled="item.status !== 'PUBLIC'"
      :aria-label="`阅读帖子：${item.title}`"
      aria-haspopup="dialog"
      @click="$emit('open', item.id)"
    >
      <div class="profile-post-cover" :class="{ 'is-text': !item.photoFileIds.length || failed }">
        <img
          v-if="item.photoFileIds.length && !failed"
          :src="`/api/files/${item.photoFileIds[0]}/content`"
          :alt="item.title"
          loading="lazy"
          @error="failed = true"
        />
        <p v-else>{{ item.body }}</p>
        <span v-if="item.status !== 'PUBLIC'" class="profile-post-hidden">已下架 · 仅自己可见</span>
        <span v-else-if="item.promotion" class="profile-post-promotion">推广帖</span>
      </div>
      <h2>{{ item.title }}</h2>
    </button>
    <div class="profile-post-byline">
      <UserAvatar :user-id="item.author.userId" :name="item.author.username || item.author.displayName" :photo-file-id="item.author.avatarFileId" />
      <RouterLink :to="`/users/${item.author.userId}`" class="profile-post-author">{{
        item.author.username || item.author.displayName
      }}</RouterLink>
      <button
        class="profile-post-like"
        :aria-label="`${item.liked ? '取消点赞' : '点赞'}帖子：${item.title}`"
        :aria-pressed="item.liked"
        :disabled="busy || item.status !== 'PUBLIC'"
        @click="$emit('like', item)"
      >
        <OutlineIcon name="heart" :size="20" /><span>{{ item.likeCount }}</span>
      </button>
    </div>
    <button
      v-if="own && item.status === 'PUBLIC'"
      class="profile-post-hide"
      :disabled="busy"
      @click="$emit('hide', item)"
    >
      下架帖子
    </button>
  </article>
</template>
