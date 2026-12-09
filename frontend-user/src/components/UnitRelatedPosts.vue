<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { request } from '../api'
import { localTime, type Page } from '../types'
import OutlineIcon from './OutlineIcon.vue'
import PaginationBar from './PaginationBar.vue'
import PostDetailDialog from './PostDetailDialog.vue'

interface UnitPostSummary {
  id: number
  title: string
  excerpt: string
  authorUsername: string
  createdAt: string
  coverFileId: number | null
}

const props = defineProps<{ propertyId: number; unitId: number }>()
const posts = ref<Page<UnitPostSummary> | null>(null)
const selected = ref<number | null>(null)
const busy = ref(true), error = ref(''), requestedPage = ref(1)
const failedCovers = ref(new Set<number>())
const size = 6
let pending: AbortController | undefined

async function load(page = 1) {
  pending?.abort()
  const controller = new AbortController()
  pending = controller
  requestedPage.value = page
  busy.value = true
  error.value = ''
  try {
    const result = await request<Page<UnitPostSummary>>(
      `/api/properties/${props.propertyId}/units/${props.unitId}/posts?page=${page}&size=${size}`,
      { signal: controller.signal }, false,
    )
    if (controller.signal.aborted) return
    const lastPage = Math.max(1, Math.ceil(result.total / size))
    if (page > lastPage) {
      void load(lastPage)
      return
    }
    posts.value = result
  } catch (e) {
    if (!controller.signal.aborted) error.value = (e as Error).message
  } finally {
    if (!controller.signal.aborted) busy.value = false
  }
}

watch(() => [props.propertyId, props.unitId], () => {
  selected.value = null
  posts.value = null
  failedCovers.value.clear()
  void load()
}, { immediate: true })
onBeforeUnmount(() => pending?.abort())
</script>

<template>
  <section class="unit-posts" aria-labelledby="unit-posts-heading">
    <header class="unit-posts-heading">
      <h2 id="unit-posts-heading">关联帖子</h2>
      <span v-if="posts?.total && !error">共 {{ posts.total }} 篇<template v-if="posts.total > 1"> · 最新发布在前</template></span>
    </header>
    <p v-if="busy" class="unit-posts-state" role="status">正在读取关联帖子…</p>
    <div v-else-if="error" class="unit-posts-state" role="alert">
      <span>关联帖子加载失败。{{ error }}</span>
      <button class="text-button" @click="load(requestedPage)">重新加载帖子</button>
    </div>
    <template v-else-if="posts?.items.length">
      <ul class="unit-post-list">
        <li v-for="item in posts.items" :key="item.id">
          <button type="button" class="unit-post" :aria-label="`阅读帖子：${item.title}`"
            aria-haspopup="dialog" @click="selected = item.id">
            <img v-if="item.coverFileId && !failedCovers.has(item.coverFileId)"
              :src="`/api/files/${item.coverFileId}/content`" alt="" loading="lazy"
              @error="failedCovers.add(item.coverFileId)" />
            <div class="unit-post-copy">
              <h3>{{ item.title }}</h3>
              <p>{{ item.excerpt }}</p>
              <div class="unit-post-meta">
                <span>{{ item.authorUsername }}</span>
                <time :datetime="item.createdAt">{{ localTime(item.createdAt) }}</time>
              </div>
            </div>
            <span class="unit-post-open" aria-hidden="true">阅读帖子<OutlineIcon name="next" :size="14" /></span>
          </button>
        </li>
      </ul>
      <PaginationBar :page="posts.page" :size="posts.size" :total="posts.total" @change="load" />
    </template>
    <p v-else class="unit-posts-state"><OutlineIcon name="book" :size="20" />这个出租单元暂时没有公开的关联帖子。</p>
    <PostDetailDialog v-if="selected !== null" :id="selected" @close="selected = null" />
  </section>
</template>

<style scoped>
.unit-posts { margin-top: 22px; }
.unit-siblings + .unit-posts { border-top: 1px solid var(--unit-line); padding-top: 20px; }
.unit-posts-heading, .unit-posts-state, .unit-post-meta { display: flex; align-items: center; flex-wrap: wrap; }
.unit-posts-heading { justify-content: space-between; gap: 4px 16px; margin-bottom: 14px; }
.unit-posts-heading span, .unit-posts-state, .unit-post-meta { color: var(--unit-muted); }
.unit-posts-state { gap: 9px; padding: 15px 0; }
.unit-post-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.unit-post {
  display: flex;
  align-items: center;
  gap: 16px;
  width: 100%;
  height: 100%;
  text-align: left;
  color: inherit;
  font-weight: inherit;
  background: transparent;
  padding: 16px;
  border: 1px solid var(--unit-line);
  border-radius: 11px;
}
.unit-post:hover, .unit-post:focus-visible { border-color: var(--unit-brand); background: var(--theme-hover, #f4f8f5); }
.unit-post-copy { flex: 1; min-width: 0; }
.unit-post h3, .unit-post p {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  overflow: hidden;
  overflow-wrap: anywhere;
}
.unit-post h3 { margin: 0; font-size: 19px; line-height: 1.4; }
.unit-post p { max-width: 60em; margin-top: 5px; color: var(--unit-muted); line-height: 1.55; }
.unit-post-meta { gap: 2px 12px; margin-top: 10px; font-size: 13px; }
.unit-post-meta span { overflow-wrap: anywhere; }
.unit-post img { flex: none; width: 88px; height: 88px; border-radius: 6px; object-fit: cover; }
.unit-post-list > li:only-child { grid-column: 1 / -1; }
.unit-post-open { display: none; }
@media (min-width: 721px) {
  li:only-child .unit-post-open {
    display: inline-flex; align-items: center; gap: 4px; color: var(--unit-brand);
    padding-left: 16px; border-left: 1px solid var(--unit-line);
  }
}
@media (max-width: 720px) {
  .unit-post-list { grid-template-columns: 1fr; }
  .unit-post { gap: 12px; padding: 12px; }
  .unit-post img { width: 72px; height: 72px; }
}
</style>
