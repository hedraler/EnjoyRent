<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { request } from '../api'
import { emptyPage, type Post } from '../journey'
import { money, type Page, type Property } from '../types'
import PaginationBar from '../components/PaginationBar.vue'
const tab = ref<'posts' | 'properties'>('posts'),
  posts = ref(emptyPage<Post>()),
  properties = ref(emptyPage<Property>()),
  error = ref(''),
  busy = ref(false)
let sequence = 0
async function load(page = 1) {
  const current = ++sequence
  busy.value = true
  error.value = ''
  try {
    const data = await request<Page<Post | Property>>(
      `${tab.value === 'posts' ? '/api/favorites' : '/api/me/favorite-properties'}?page=${page}&size=12`,
    )
    if (current === sequence) {
      if (tab.value === 'posts') posts.value = data as Page<Post>
      else properties.value = data as Page<Property>
    }
  } catch (e) {
    if (current === sequence) error.value = (e as Error).message
  } finally {
    if (current === sequence) busy.value = false
  }
}
async function remove(id: number) {
  if (busy.value) return
  busy.value = true
  try {
    await request(tab.value === 'posts' ? `/api/favorites/${id}` : `/api/properties/${id}/favorite`, {
      method: 'DELETE',
    })
    await load()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function select(value: 'posts' | 'properties') {
  tab.value = value
  void load()
}
onMounted(() => load())
onBeforeUnmount(() => sequence++)
</script>
<template>
  <section class="container page">
    <h1>我的收藏</h1>
    <div class="page-tabs" aria-label="收藏分类">
      <button :aria-pressed="tab === 'posts'" @click="select('posts')">帖子</button
      ><button :aria-pressed="tab === 'properties'" @click="select('properties')">房源</button>
    </div>
    <p v-if="error" role="alert" class="alert">
      {{ error }} <button class="text-button" @click="load()">重试</button>
    </p>
    <p v-if="busy" role="status">正在读取收藏…</p>
    <template v-else-if="tab === 'posts'"
      ><article v-for="item in posts.items" :key="item.id" class="panel">
        <h2>
          <RouterLink :to="`/posts/${item.id}`">{{ item.title }}</RouterLink>
        </h2>
        <p>{{ item.body }}</p>
        <button class="text-button" @click="remove(item.id)">取消收藏</button>
      </article>
      <p v-if="!posts.items.length" class="empty-state">还没有收藏帖子。</p>
      <PaginationBar :page="posts.page" :size="posts.size" :total="posts.total" @change="load" /></template
    ><template v-else
      ><article v-for="item in properties.items" :key="item.id" class="panel favorite-property">
        <img
          v-if="item.photoFileIds[0]"
          :src="`/api/files/${item.photoFileIds[0]}/content`"
          :alt="item.title"
        />
        <div>
          <h2>
            <RouterLink :to="`/find?homePost=${item.id}`">{{ item.title }}</RouterLink>
          </h2>
          <p>{{ item.city }} · {{ item.district }} · {{ item.community }}</p>
          <p v-if="item.units.length">
            ¥{{ money(Math.min(...item.units.map((u) => u.monthlyRentFen))) }} / 月
          </p>
          <button class="text-button" @click="remove(item.id)">取消收藏</button>
        </div>
      </article>
      <p v-if="!properties.items.length" class="empty-state">还没有收藏公开房源。</p>
      <PaginationBar :page="properties.page" :size="properties.size" :total="properties.total" @change="load"
    /></template>
  </section>
</template>
