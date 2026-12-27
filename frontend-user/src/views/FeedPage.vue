<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { request, user } from '../api'
import { emptyPage, type Post, type PostPage } from '../journey'
import OutlineIcon from '../components/OutlineIcon.vue'
import PaginationBar from '../components/PaginationBar.vue'
import PostDetailDialog from '../components/PostDetailDialog.vue'
import FlashCoupons from '../components/FlashCoupons.vue'
import PostCard from '../components/PostCard.vue'
const posts = ref<PostPage>(emptyPage<Post>()),
  q = ref(''),
  applied = ref(''),
  busy = ref(true),
  error = ref('')
const selected = ref<number | null>(null)
const requestedPage = ref(1)
let sequence = 0
let pending: AbortController | undefined
/** 首页只查询社区内容，搜索和翻页使用已提交条件。 */
async function load(page = requestedPage.value, keyword = applied.value) {
  const current = ++sequence
  pending?.abort()
  pending = new AbortController()
  requestedPage.value = page
  applied.value = keyword
  busy.value = true
  error.value = ''
  try {
    const data = await request<PostPage>(
      `/api/posts?q=${encodeURIComponent(keyword)}&page=${page}&size=12${keyword ? '&exactTotal=false' : ''}`,
      { signal: pending.signal },
      true,
    )
    if (current === sequence) {
      posts.value = data
    }
  } catch (e) {
    if (current === sequence) error.value = (e as Error).message
  } finally {
    if (current === sequence) busy.value = false
  }
}
function recommend() {
  q.value = ''
  void load(1, '')
}
watch(
  () => user.value?.id,
  () => {
    posts.value.items = []
    selected.value = null
    void load(1)
  },
)
onMounted(() => {
  void load()
})
onBeforeUnmount(() => {
  pending?.abort()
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
          type="search"
          class="discovery-keyword"
          maxlength="100"
          @input="!($event.target as HTMLInputElement).value && applied && recommend()"
          placeholder="搜索租住体验、生活分享与推广帖子"
        /><button v-if="q || applied" class="feed-clear" type="button" aria-label="清除关键词" @click="recommend">
          <OutlineIcon name="close" :size="16" />
        </button><button class="discovery-search-button" aria-label="搜索帖子">
          <OutlineIcon name="search" :size="20" /><span>搜索</span>
        </button>
      </form>
    </header>
    <div class="discovery-content" role="region" :aria-label="applied ? '帖子搜索结果' : '推荐帖子'" tabindex="0">
      <FlashCoupons />
      <div class="discovery-category-row">
        <nav class="discovery-categories" aria-label="推荐导航">
          <button :aria-pressed="!applied" @click="recommend">推荐</button>
        </nav>
        <RouterLink to="/find" class="text-button">去找房</RouterLink>
      </div>
      <div class="discovery-feed-heading">
        <div class="discovery-feed-title">
          <h1>{{ applied ? '“' + applied + '”的搜索结果' : '发现生活里的好去处' }}</h1>
          <span v-if="!applied">分享租住日常，也发现理想的家</span>
        </div>
        <p v-if="!error" class="browse-count" role="status">
          {{ busy ? '正在读取帖子…' : posts.total == null ? '本页 ' + posts.items.length + ' 篇分享' : '共 ' + posts.total + ' 篇分享' }}
        </p>
      </div>
      <div v-if="error" class="browse-state" role="alert">
        <p>{{ error }}</p>
        <button class="secondary" @click="load()">重新加载帖子</button>
      </div>
      <div v-else-if="!busy && !posts.items.length && posts.total" class="browse-state">
        <p>这一页没有帖子了。</p><button class="secondary" @click="load(1)">返回第一页</button>
      </div>
      <div v-else-if="!busy && !posts.items.length && applied" class="browse-state">
        <OutlineIcon name="search" :size="40" />
        <h2>没有找到相关帖子</h2>
        <p>可以换个关键词，或去找房按地区、月租筛选。</p>
      </div>
      <div v-else-if="!busy && !posts.items.length" class="browse-state">
        <OutlineIcon name="compass" :size="40" />
        <h2>还没有公开分享</h2>
        <p>发布一篇租住日常，让更多人遇见你的生活。</p>
        <RouterLink to="/posts/new" class="button">发布帖子</RouterLink>
      </div>
      <div v-else-if="!busy" class="discovery-masonry feed-grid" :class="{ 'feed-search-results': applied }">
        <PostCard v-for="post in posts.items" :key="post.id" :post="post" @open="selected = $event" />
      </div>
      <PaginationBar v-if="!busy && !error" :page="posts.page" :size="posts.size" :total="posts.total" :has-next="posts.hasNext" @change="load" />
    </div>
    <PostDetailDialog v-if="selected !== null" :id="selected" @close="selected = null" />
  </section>
</template>
