<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
const route = useRoute(),
  owner = computed(() => route.path.startsWith('/owner'))
const links = computed(() =>
  owner.value
    ? [
        { to: '/owner/properties', name: '房源管理' },
        { to: '/owner/bookings', name: '接待预约' },
        { to: '/owner/contracts', name: '租赁合同' },
        { to: '/owner/cooperations', name: '推广合作' },
        { to: '/owner/wallet', name: '推广预算' },
      ]
    : [
        { to: '/creator', name: '内容管理' },
        { to: '/creator/cooperations', name: '推广合作' },
        { to: '/creator/rewards', name: '推荐收益' },
        { to: '/creator/wallet', name: '我的资金' },
      ],
)
</script>
<template>
  <section class="user-workspace">
    <header class="user-workspace-heading">
      <div>
        <h1>{{ owner ? '房东工作台' : '创作者工作台' }}</h1>
        <p>{{ owner ? '管理自己的房源、接待和租赁。' : '管理内容，查看授权合作与推荐收益。' }}</p>
      </div>
      <RouterLink :to="owner ? '/owner/properties/new' : '/posts/new'" class="button">{{
        owner ? '发布房源' : '发布帖子'
      }}</RouterLink>
    </header>
    <nav class="workspace-tabs" aria-label="工作台栏目">
      <RouterLink v-for="link in links" :key="link.to" :to="link.to" exact-active-class="is-selected">{{
        link.name
      }}</RouterLink>
    </nav>
    <RouterView :key="$route.fullPath" />
  </section>
</template>
