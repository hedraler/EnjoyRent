<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { request, user } from '../api'
import MyPosts from '../components/MyPosts.vue'
const profile = ref({ displayName: user.value?.username ?? '', bio: '' }),
  error = ref('')
onMounted(async () => {
  try {
    profile.value = await request('/api/profile')
  } catch (e) {
    error.value = (e as Error).message
  }
})
</script>
<template>
  <section class="container page">
    <header class="page-heading profile-heading">
      <div class="profile-avatar">{{ profile.displayName.slice(0, 1) }}</div>
      <div>
        <h1>{{ profile.displayName }}</h1>
        <p class="muted">{{ profile.bio || '分享生活，也寻找属于自己的家。' }}</p>
      </div>
      <RouterLink to="/me/settings" class="secondary button">编辑资料</RouterLink>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <h2 class="subheading">我的帖子</h2>
    <MyPosts />
  </section>
</template>
