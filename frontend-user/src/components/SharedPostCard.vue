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
