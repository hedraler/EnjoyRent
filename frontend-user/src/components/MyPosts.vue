<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { post, request } from '../api'
import { emptyPage, type Post } from '../journey'
import { localTime, type Page } from '../types'
import PaginationBar from './PaginationBar.vue'
const items = ref(emptyPage<Post>()),
  loading = ref(true),
  busy = ref(false),
  error = ref('')
let sequence = 0
async function load(page = 1) {
  const current = ++sequence
  loading.value = true
  error.value = ''
  try {
    const result = await request<Page<Post>>(`/api/me/posts?page=${page}&size=12`)
    if (current === sequence) items.value = result
  } catch (e) {
    if (current === sequence) error.value = (e as Error).message
  } finally {
    if (current === sequence) loading.value = false
  }
}
async function hide(item: Post) {
  if (busy.value) return
  busy.value = true
  try {
    await post(`/api/posts/${item.id}/hide`, { version: item.version, reason: '作者主动下架本人帖子' })
    await load(items.value.page)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(() => load())
onBeforeUnmount(() => sequence++)
</script>
<template>
  <section aria-label="我的帖子">
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load(items.page)">重试</button>
    </p>
    <p v-if="loading" role="status">正在读取我的帖子…</p>
    <p v-else-if="!items.items.length" class="empty-state">
      还没有发布帖子。<RouterLink to="/posts/new">发布第一篇分享</RouterLink>
    </p>
    <article v-for="item in items.items" :key="item.id" class="panel own-post">
      <div>
        <h2>{{ item.title }}</h2>
        <p class="hint">
          {{ localTime(item.createdAt) }} · {{ item.status === 'PUBLIC' ? '公开' : '已下架'
          }}{{ item.cooperationId ? ' · 合作推广' : '' }}
        </p>
        <p class="description">{{ item.body }}</p>
      </div>
      <div class="actions">
        <RouterLink v-if="item.status === 'PUBLIC'" :to="`/posts/${item.id}`">查看帖子</RouterLink
        ><button v-if="item.status === 'PUBLIC'" class="text-button" :disabled="busy" @click="hide(item)">
          下架帖子
        </button>
      </div>
    </article>
    <PaginationBar :page="items.page" :size="items.size" :total="items.total" @change="load" />
  </section>
</template>
