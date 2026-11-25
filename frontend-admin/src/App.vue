<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { logout, user } from './api'
import { ref } from 'vue'
const route = useRoute(),
  router = useRouter(),
  error = ref('')
async function leave() {
  try {
    await logout()
    await router.push('/login')
  } catch (e) {
    error.value = (e as Error).message
  }
}
</script>
<template>
  <aside v-if="route.path !== '/login'" class="admin-sidebar">
    <strong>享租客 · 管理端</strong>
    <nav aria-label="管理端导航">
      <RouterLink to="/admin">身份与房源审核</RouterLink><RouterLink to="/bookings">预约与成交核查</RouterLink
      ><RouterLink to="/contracts">合同与租金</RouterLink
      ><RouterLink to="/service?tab=cases">举报与申诉</RouterLink
      ><RouterLink to="/service?tab=events">操作审计</RouterLink
      ><RouterLink to="/wallet">资金核对</RouterLink>
    </nav>
    <span>{{ user?.username }}</span
    ><button class="text-button" @click="leave">退出管理端</button>
  </aside>
  <main :class="{ 'admin-main': route.path !== '/login' }">
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <RouterView :key="`${route.fullPath}:${user?.id}`" />
  </main>
</template>
