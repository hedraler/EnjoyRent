<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { request } from '../api'
import { sampleParagraphs, type SamplePost } from '../creator-application'
import type { Page } from '../types'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ accountName: string; savedPostId: number | null }>()
const emit = defineEmits<{ close: []; use: [post: SamplePost]; write: [] }>()
const dialog = ref<HTMLDialogElement>()
const search = ref<HTMLInputElement>()
const query = ref('')
const posts = ref<SamplePost[]>([])
const candidate = ref<SamplePost | null>(null)
const page = ref(1),
  size = 10,
  total = ref(0)
const pageCount = computed(() => Math.ceil(total.value / size))
const loading = ref(true),
  error = ref('')
let revision = 0
let debounce: ReturnType<typeof setTimeout> | undefined
let openWriterOnClose = false
const dateFormat = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric' })
function publishedDate(post: SamplePost) {
  return dateFormat.format(new Date(post.createdAt))
}
async function load(target: number) {
  const current = ++revision
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ q: query.value.trim(), page: String(target), size: String(size) })
    const data = await request<Page<SamplePost>>('/api/me/creator-enrollment/posts?' + params)
    if (current !== revision) return
    page.value = data.page
    total.value = data.total
    posts.value = data.items
    candidate.value = data.items.find((item) => item.id === props.savedPostId) ?? data.items[0] ?? null
  } catch (reason) {
    if (current !== revision) return
    posts.value = []
    candidate.value = null
    error.value = (reason as Error).message
  } finally {
    if (current === revision) loading.value = false
  }
}
watch(
  query,
  () => {
    ++revision
    clearTimeout(debounce)
    loading.value = true
    candidate.value = null
    posts.value = []
    debounce = setTimeout(() => void load(1), 180)
  },
  { flush: 'sync' },
)
onMounted(() => {
  dialog.value?.showModal()
  search.value?.focus({ preventScroll: true })
  void load(1)
})
onBeforeUnmount(() => {
  ++revision
  clearTimeout(debounce)
})
function usePost() {
  if (loading.value || !candidate.value) return
  emit('use', candidate.value)
  dialog.value?.close()
}
function openWriter() {
  openWriterOnClose = true
  dialog.value?.close()
}
function close() {
  if (openWriterOnClose) emit('write')
  else emit('close')
}
</script>

<template>
  <dialog
    ref="dialog"
    id="creator-picker"
    closedby="any"
    class="ca-dialog"
    aria-labelledby="picker-title"
    aria-describedby="picker-description"
    @close="close"
  >
    <header class="dialog-head">
      <div class="head-copy">
        <h2 id="picker-title">选择我的普通帖</h2>
        <p id="picker-description">从当前账号「{{ accountName }}」已发布的普通帖中选择一篇作为样稿。</p>
      </div>
      <button type="button" class="close-button" aria-label="关闭选帖浮窗" @click="dialog?.close()">
        <OutlineIcon name="close" :size="19" />
      </button>
    </header>
    <div class="picker-body">
      <section class="picker-library" aria-label="我的帖子列表">
        <label class="picker-search">
          <OutlineIcon name="search" :size="17" />
          <input
            ref="search"
            v-model="query"
            type="search"
            maxlength="100"
            aria-label="搜索我的帖子标题"
            placeholder="搜索帖子标题"
            autocomplete="off"
          />
        </label>
        <p v-if="loading" class="picker-notice" role="status">正在读取帖子…</p>
        <div v-else-if="error" class="picker-notice" role="alert">
          {{ error }} <button type="button" class="text-button" @click="load(page)">重试</button>
        </div>
        <template v-else-if="posts.length">
          <div id="post-list" role="radiogroup" aria-label="可选普通帖">
            <label v-for="item in posts" :key="item.id" class="picker-row">
              <input
                type="radio"
                name="sample-post"
                :checked="candidate?.id === item.id"
                :aria-label="item.title || '无标题普通帖'"
                @change="candidate = item"
              />
              <span class="picker-thumb" aria-hidden="true"
                ><img
                  v-if="item.photoFileIds.length"
                  :src="`/api/files/${item.photoFileIds[0]}/content`"
                  alt=""
                /><template v-else>文</template></span
              >
              <span class="picker-row-copy">
                <strong>{{ item.title || '无标题普通帖' }}</strong>
                <small>{{ item.photoFileIds.length ? '图文帖' : '文字帖' }}　{{ publishedDate(item) }}</small>
              </span>
              <span class="picker-radio" aria-hidden="true"><OutlineIcon name="check" :size="12" /></span>
            </label>
          </div>
          <nav v-if="pageCount > 1" class="picker-pages" aria-label="普通帖分页">
            <button type="button" aria-label="上一页" :disabled="page <= 1" @click="load(page - 1)">
              <OutlineIcon name="previous" :size="14" />
            </button>
            <span>{{ page }} / {{ pageCount }}</span>
            <button type="button" aria-label="下一页" :disabled="page >= pageCount" @click="load(page + 1)">
              <OutlineIcon name="next" :size="14" />
            </button>
          </nav>
        </template>
        <div v-else id="post-empty" role="status">
          <strong>没有找到可选的帖子</strong>
          <p>
            {{ query.trim() ? '可以换个关键词，或现场写一份样稿。' : '可以先现场写一份样稿，作为申请材料。' }}
          </p>
          <button v-if="query.trim()" type="button" class="text-button" @click="query = ''">清除搜索</button>
          <button type="button" class="text-button" @click="openWriter">现场写样稿</button>
        </div>
      </section>
      <section v-if="candidate && !loading" id="post-focus" aria-label="所选帖子的内容预览">
        <div v-if="candidate.photoFileIds.length" id="focus-media">
          <img :src="`/api/files/${candidate.photoFileIds[0]}/content`" :alt="candidate.title + '封面'" />
        </div>
        <div class="picker-reading">
          <h3 id="focus-title">{{ candidate.title || '无标题普通帖' }}</h3>
          <p id="focus-meta">{{ accountName }}　 ·　 {{ publishedDate(candidate) }}发布</p>
          <div id="focus-text">
            <p v-for="(paragraph, index) in sampleParagraphs(candidate.body)" :key="index">{{ paragraph }}</p>
          </div>
        </div>
      </section>
    </div>
    <footer class="dialog-foot">
      <span id="pick-status" role="status">{{ candidate && !loading ? '已选 1 篇' : '未选择帖子' }}</span>
      <div class="picker-actions">
        <button type="button" class="secondary" @click="dialog?.close()">取消</button>
        <button type="button" class="primary" :disabled="!candidate || loading" @click="usePost">
          使用这篇帖子
        </button>
      </div>
    </footer>
  </dialog>
</template>
