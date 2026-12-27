<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { post, request, user } from '../api'
import type { Cooperation, Post } from '../journey'
import type { Page } from '../types'
import OutlineIcon from '../components/OutlineIcon.vue'
import FileUploader from '../components/FileUploader.vue'
import UnsavedChanges from '../components/UnsavedChanges.vue'
const router = useRouter(),
  mode = ref<'image' | 'text'>('image'),
  title = ref(''),
  body = ref(''),
  photos = ref<number[]>([]),
  cooperationId = ref<number | null>(null)
const requestedCooperation = Number(useRoute().query.cooperationId) || null
const choices = ref<Cooperation[]>([]),
  page = ref(0),
  total = ref(0),
  loading = ref(false),
  uploading = ref(false),
  sending = ref(false),
  error = ref('')
const preview = ref<HTMLDialogElement | null>(null)
const published = ref(false)
const dirty = computed(() => !published.value && !!(title.value || body.value || photos.value.length ||
  uploading.value || (cooperationId.value && cooperationId.value !== requestedCooperation)))
let alive = true
const eligible = computed(() =>
  choices.value.filter(
    (item) =>
      item.creatorUserId === user.value?.id &&
      item.status === 'ACTIVE' &&
      new Date(item.expiresAt).getTime() > Date.now(),
  ),
)
const effectivePhotos = computed(() => (mode.value === 'image' ? photos.value : []))
async function load() {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    const value = await request<Page<Cooperation>>(
      `/api/cooperations?perspective=creator&page=${page.value + 1}&size=50`,
    )
    if (alive) {
      choices.value = [...new Map([...choices.value, ...value.items].map((item) => [item.id, item])).values()]
      page.value = value.page
      total.value = value.total
      if (
        !cooperationId.value &&
        requestedCooperation &&
        eligible.value.some((item) => item.id === requestedCooperation)
      )
        cooperationId.value = requestedCooperation
    }
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) loading.value = false
  }
}
async function publish() {
  if (sending.value || uploading.value || loading.value) return
  if (!cooperationId.value || !eligible.value.some((item) => item.id === cooperationId.value)) {
    error.value = '请选择本人已授权且仍有效的推广房源'
    return
  }
  sending.value = true
  error.value = ''
  try {
    const value = await post<Post>('/api/creator/posts', {
      title: title.value.trim(),
      body: body.value.trim(),
      photoFileIds: effectivePhotos.value,
      cooperationId: cooperationId.value,
      province: '',
      city: '',
      district: '',
    })
    published.value = true
    if (alive) await router.push({ path: '/creator/posts', query: { published: String(value.id) } })
  } catch (e) {
    if (alive) error.value = (e as Error).message
  } finally {
    if (alive) sending.value = false
  }
}
onMounted(async () => {
  await load()
  // 从合作清单进入时定位目标授权；它可能不在默认第一页中。
  while (
    alive &&
    requestedCooperation &&
    !cooperationId.value &&
    !error.value &&
    choices.value.length < total.value
  ) {
    const priorPage = page.value
    await load()
    if (page.value === priorPage) break
  }
})
onBeforeUnmount(() => {
  alive = false
  preview.value?.close()
})
</script>
<template>
  <section aria-label="创作者发布推广帖">
    <UnsavedChanges :dirty="dirty" :saving="sending" />
    <header class="cw-page-heading">
      <div>
        <h1>发布推广帖</h1>
        <p>分享真实体验，让好房与合适的人相遇。</p>
      </div>
      <RouterLink to="/creator/posts" class="cw-link"
        >管理我的帖子<OutlineIcon name="arrow" class="cw-icon"
      /></RouterLink>
    </header>
    <p v-if="error" role="alert" class="cw-error">
      {{ error }}<button v-if="!choices.length" @click="load">重试读取合作</button>
    </p>
    <form class="cw-publish-card" @submit.prevent="publish">
      <fieldset class="cw-publish-fieldset" :disabled="sending">
        <div class="cw-publish-card-top">
          <div class="cw-publish-tabs" role="tablist" aria-label="发布方式">
            <button
              type="button"
              class="cw-publish-tab"
              :class="{ active: mode === 'image' }"
              role="tab"
              :aria-selected="mode === 'image'"
              :disabled="sending"
              @click="mode = 'image'"
            >
              <OutlineIcon name="image" class="cw-icon" />发布图文</button
            ><button
              type="button"
              class="cw-publish-tab"
              :class="{ active: mode === 'text' }"
              role="tab"
              :aria-selected="mode === 'text'"
              :disabled="sending"
              @click="mode = 'text'"
            >
              <OutlineIcon name="text" class="cw-icon" />发布文字
            </button>
          </div>
          <span class="cw-small">每一次真实记录，都值得被看见</span>
        </div>
        <div class="cw-compose-grid">
          <div>
            <div v-show="mode === 'image'" class="cw-upload-area">
              <template v-if="!photos.length"
                ><div class="cw-upload-art">
                  <span class="cw-picture-sheet"><OutlineIcon name="image" class="cw-icon" /></span>
                </div>
                <h3>添加你拍摄的房源照片 <span class="cw-small cw-muted">（选填）</span></h3>
                <p>未上传时，将使用已关联房源的照片</p></template
              >
              <div v-else class="cw-uploaded">
                <div v-for="id in photos" :key="id" class="cw-upload-preview">
                  <img :src="`/api/files/${id}/content`" alt="已上传帖子图片" /><button
                    type="button"
                    :disabled="uploading || sending"
                    :aria-label="`移除图片${id}`"
                    @click="photos = photos.filter((value) => value !== id)"
                  >
                    <OutlineIcon name="close" :size="14" />
                  </button>
                </div>
              </div>
              <FileUploader
                v-model="photos"
                class="cw-upload-component"
                purpose="PUBLIC_IMAGE"
                label="选择图片"
                :max="9"
                @busy="uploading = $event"
              />
              <p v-if="uploading" role="status">正在上传图片…</p>
              <p class="cw-upload-hint">支持 JPG、PNG · 最多 9 张 · 单张不超过 5 MiB</p>
            </div>
            <div class="cw-field">
              <label for="creator-title"
                >帖子标题<span aria-hidden="true">{{ title.length }} / 100</span></label
              ><input
                id="creator-title"
                aria-label="帖子标题"
                v-model="title"
                required
                maxlength="100"
                :disabled="sending"
                placeholder="一个好标题，让你的分享更容易被发现"
              />
            </div>
            <div class="cw-field">
              <label for="creator-body"
                >分享内容<span aria-hidden="true">{{ body.length }} / 5000</span></label
              ><textarea
                id="creator-body"
                aria-label="分享内容"
                v-model="body"
                required
                maxlength="5000"
                :disabled="sending"
                :class="{ 'cw-text-mode': mode === 'text' }"
                placeholder="写下这套房子打动你的地方，分享真实的租住体验…"
              ></textarea>
            </div>
          </div>
          <aside>
            <section class="cw-settings-panel">
              <h3>发布设置</h3>
              <div class="cw-field">
                <label for="creator-cooperation"
                  >关联推广房源<span class="cw-required" aria-hidden="true">必选</span></label
                ><select
                  id="creator-cooperation"
                  aria-label="关联推广房源"
                  v-model="cooperationId"
                  required
                  :disabled="loading || sending"
                >
                  <option :value="null" disabled>请选择已授权的推广房源</option>
                  <option v-for="item in eligible" :key="item.id" :value="item.id">
                    出租对象 #{{ item.unitId }}
                  </option>
                </select>
              </div>
              <p class="cw-settings-copy">仅可选择本人已获授权且合作有效的房源。地区使用关联房源的信息。</p>
              <p v-if="!loading && !eligible.length" class="cw-settings-copy">
                暂无可发布的已授权房源。<RouterLink to="/creator/cooperations" class="cw-link"
                  >前往推广合作</RouterLink
                >
              </p>
              <button
                v-if="choices.length < total"
                type="button"
                class="cw-link"
                :disabled="loading"
                @click="load"
              >
                加载更多合作
              </button>
              <p v-if="loading" class="cw-settings-copy" role="status">正在读取合作…</p>
              <div class="cw-settings-rule"></div>
              <p class="cw-icon-inline"><OutlineIcon name="image" class="cw-icon" />图片展示方式</p>
              <p class="cw-muted">
                优先展示你上传的帖子图片；<br />未上传时，使用关联房源照片；<br />两者均无图片时，显示为文字帖。
              </p>
              <div class="cw-settings-rule"></div>
              <p class="cw-icon-inline"><OutlineIcon name="shield" class="cw-icon" />分享前的小提醒</p>
              <p class="cw-muted">
                真实描述房源和居住体验。<br />请勿上传他人的隐私信息。<br />创作者中心仅发布已授权房源的推广帖。
              </p>
            </section>
          </aside>
        </div>
        <div class="cw-publish-footer">
          <p>发布后可在「内容管理」中查看或下架帖子</p>
          <div class="cw-button-group">
            <button type="button" class="cw-subtle-button" :disabled="sending" @click="preview?.showModal()">
              预览效果</button
            ><button
              class="cw-primary-button"
              :disabled="sending || uploading || loading || !cooperationId || !title.trim() || !body.trim()"
            >
              <OutlineIcon name="send" class="cw-icon" />{{ sending ? '发布中…' : '发布推广帖' }}
            </button>
          </div>
        </div>
      </fieldset>
    </form>
    <dialog ref="preview" class="cw-draft-preview" aria-label="帖子发布预览">
      <header>
        <h2>帖子发布预览</h2>
        <button type="button" aria-label="关闭发布预览" @click="preview?.close()">
          <OutlineIcon name="close" />
        </button>
      </header>
      <img
        v-if="effectivePhotos.length"
        :src="`/api/files/${effectivePhotos[0]}/content`"
        alt="帖子预览首图"
      />
      <h3>{{ title || '尚未填写标题' }}</h3>
      <p>{{ body || '尚未填写内容' }}</p>
      <p v-if="!effectivePhotos.length" class="cw-muted">
        未上传帖子图片，发布后将按关联房源照片展示；房源无图时展示文字。
      </p>
    </dialog>
  </section>
</template>
