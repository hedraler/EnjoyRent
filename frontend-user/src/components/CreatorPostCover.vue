<script setup lang="ts">
import { ref } from 'vue'
import type { Post } from '../journey'
defineProps<{ post: Post }>()
const failed = ref(false)
</script>
<template>
  <img
    v-if="post.photoFileIds.length && !failed"
    class="cw-post-cover"
    :src="`/api/files/${post.photoFileIds[0]}/content`"
    :alt="post.title"
    @error="failed = true"
  />
  <div v-else class="cw-text-cover">
    <span>{{ post.body.slice(0, 34) }}</span>
  </div>
</template>
