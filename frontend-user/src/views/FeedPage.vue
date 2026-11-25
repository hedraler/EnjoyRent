<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { request, user } from '../api'
import { type Page } from '../types'
import { emptyPage, type Post } from '../journey'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import PostDetail from '../components/PostDetail.vue'
import PostCard from '../components/PostCard.vue'
const posts = ref(emptyPage<Post>()),
  q = ref(''),
  applied = ref(''),
  busy = ref(true),
  error = ref('')
const selected = ref<number | null>(null),
  dialog = ref<HTMLDialogElement | null>(null)
let sequence = 0
/** 首页只查询社区内容，搜索和翻页使用已提交条件。 */
async function load(page = 1, keyword = applied.value) {
  const current = ++sequence
  busy.value = true
  error.value = ''
  try {
    const data = await request<Page<Post>>(
      `/api/posts?q=${encodeURIComponent(keyword)}&page=${page}&size=12`,
      {},
      true,
    )
    if (current === sequence) {
      posts.value = data
      applied.value = keyword
    }
  } catch (e) {
    if (current === sequence) error.value = (e as Error).message
  } finally {
    if (current === sequence) busy.value = false
  }
}
function open(id: number) {
  selected.value = id
  dialog.value?.showModal()
}
function close() {
  dialog.value?.close()
  selected.value = null
}
watch(
  () => user.value?.id,
  () => {
    posts.value.items = []
    close()
    void load(1)
  },
)
onMounted(() => {
  void load()
})
onBeforeUnmount(() => {
  sequence++
})
</script>
<template>
  <section class="feed-page discovery-page">
    <header class="discovery-top">
      <form
        class="discovery-search feed-search"
        role="search"
        aria-label="搜索帖子"
        @submit.prevent="load(1, q.trim())"
      >
        <label for="feed-q" class="visually-hidden">帖子关键词</label
        ><input
          id="feed-q"
          v-model="q"
          class="discovery-keyword"
          maxlength="100"
          placeholder="搜索租住体验、生活分享与推广帖子"
        /><button class="discovery-search-button" :disabled="busy" aria-label="搜索帖子">
          <OutlineIcon name="search" :size="20" /><span>搜索</span>
        </button>
      </form>
    </header>
    <div class="discovery-content" role="region" aria-label="推荐帖子" tabindex="0">
      <div class="discovery-category-row">
        <nav class="discovery-categories" aria-label="推荐导航">
          <button :disabled="busy" aria-pressed="true" @click="load(1)">推荐</button>
        </nav>
      </div>
      <div class="discovery-feed-heading">
        <div class="discovery-feed-title">
          <h1>发现生活里的好去处</h1>
          <span>分享租住日常，也发现理想的家</span>
        </div>
        <p class="browse-count" role="status">{{ busy ? '正在读取帖子…' : `共 ${posts.total} 篇分享` }}</p>
      </div>
      <div v-if="error" class="browse-state" role="alert">
        <p>{{ error }}</p>
        <button class="secondary" @click="load(posts.page)">重新加载帖子</button>
      </div>
      <div v-else-if="!busy && !posts.items.length" class="browse-state">
        <OutlineIcon name="compass" :size="40" />
        <h2>还没有公开分享</h2>
        <p>发布一篇租住日常，让更多人遇见你的生活。</p>
        <RouterLink to="/posts/new" class="button">发布帖子</RouterLink>
      </div>
      <div v-else class="discovery-masonry feed-grid">
        <PostCard v-for="post in posts.items" :key="post.id" :post="post" @open="open" />
      </div>
      <PaginationBar :page="posts.page" :size="posts.size" :total="posts.total" @change="load" />
    </div>
    <dialog ref="dialog" class="feed-post-modal" aria-label="帖子详情" @cancel.prevent="close">
      <button class="post-close" aria-label="关闭帖子详情" @click="close">
        <OutlineIcon name="close" :size="20" /></button
      ><PostDetail v-if="selected" :key="selected" :id="selected" />
    </dialog>
  </section>
</template>
