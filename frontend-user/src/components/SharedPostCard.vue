<script setup lang="ts">
import { useRoute } from 'vue-router'
import { workspaceOf, workspacePath } from '../chat-workspace'
import { ref } from 'vue'
import type { SharedPost } from '../sharing'
import UserAvatar from './UserAvatar.vue'
defineProps<{ card: SharedPost }>()
const workspace = workspaceOf(useRoute())
const failed = ref(false)
</script>
<template>
  <div class="shared-post-card" :class="{ 'is-unavailable': !card.available }">
    <template v-if="card.available">
      <RouterLink
        :to="workspacePath(workspace, '/posts/' + card.postId)"
        class="shared-post-content"
        :aria-label="`查看分享的帖子：${card.title}`"
      >
        <img
          v-if="card.photoFileId && !failed"
          :src="`/api/files/${card.photoFileId}/content`"
          alt="分享帖子的第一张图片"
          @error="failed = true"
        />
        <p v-else class="shared-post-text">{{ card.body }}</p>
        <h3 v-if="card.photoFileId && !failed">{{ card.title }}</h3>
      </RouterLink>
      <div v-if="card.authorUserId && card.authorUsername" class="shared-post-author">
        <UserAvatar :user-id="card.authorUserId" :name="card.authorUsername" /><RouterLink
          :to="workspacePath(workspace, '/users/' + card.authorUserId)"
          >{{ card.authorUsername }}</RouterLink
        >
      </div>
    </template>
    <p v-else>帖子已隐藏或暂不可查看</p>
  </div>
</template>

<style>
.shared-post-card {
  width: 270px;
  max-width: 100%;
  overflow: hidden;
  border-radius: 16px;
  background: var(--theme-raised, #f3f4f1);
  color: var(--theme-text, #384139);
  text-align: left;
}
.shared-post-content {
  display: block;
  color: inherit;
}
.shared-post-content > img {
  display: block;
  width: 100%;
  aspect-ratio: 4 / 3;
  object-fit: cover;
}
.shared-post-content > h3 {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  margin: 14px 16px 8px;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.6;
}
.shared-post-text {
  display: -webkit-box;
  -webkit-line-clamp: 6;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 180px;
  margin: 0;
  padding: 22px 18px 0;
  background: var(--theme-raised, #f2f4e7);
  color: var(--theme-text, #414c3d);
  font-size: 18px;
  font-weight: 600;
  line-height: 1.8;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}
.shared-post-author {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 16px 14px;
  color: var(--theme-muted, #939a92);
  font-size: 12px;
}
.shared-post-author > a {
  color: inherit;
}
.shared-post-author .public-avatar {
  width: 24px;
  height: 24px;
  font-size: 10px;
}
.shared-post-card.is-unavailable {
  padding: 20px;
  color: var(--theme-muted, #969d96);
  font-size: 13px;
}
</style>
