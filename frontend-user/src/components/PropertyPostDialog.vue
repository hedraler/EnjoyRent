<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ApiError, request, user } from '../api'
import { localTime, money, type Property } from '../types'
import { type PropertySocial } from '../property-post'
import PostComments from './PostComments.vue'
import UserAvatar from './UserAvatar.vue'
import OutlineIcon from './OutlineIcon.vue'
import FollowButton from './FollowButton.vue'
import { rememberView, viewerScope } from '../browsing'

const props = defineProps<{ property: Property }>()
const emit = defineEmits<{ close: [] }>()
const router = useRouter()
const dialog = ref<HTMLDialogElement | null>(null)
const discussion = ref<InstanceType<typeof PostComments> | null>(null)
const property = ref(props.property)
const social = ref<PropertySocial | null>(null)
const selectedImage = ref(0)
const failedImages = ref(new Set<number>())
const socialBusy = ref(true),
  detailBusy = ref(true),
  actionBusy = ref(false)
const socialError = ref(''),
  detailError = ref(''),
  actionError = ref('')
let alive = true
const currentImage = computed(() => property.value.photoFileIds[selectedImage.value])
const ownerName = computed(
  () => social.value?.owner.displayName || (socialBusy.value ? '正在加载房东信息' : '房东信息暂不可用'),
)
const price = computed(() => {
  const values = property.value.units.map((unit) => unit.monthlyRentFen).filter((value) => value > 0)
  return values.length
    ? { amount: money(Math.min(...values)), from: Math.min(...values) !== Math.max(...values) }
    : null
})
const endpoint = `/api/properties/${props.property.id}`

async function loadDetail() {
  const account = viewerScope()
  detailBusy.value = true
  detailError.value = ''
  try {
    const value = await request<Property>(endpoint, {}, false)
    if (alive) {
      property.value = value
      void rememberView('properties', value.id, account)
    }
  } catch (e) {
    if (alive)
      detailError.value =
        e instanceof ApiError && e.status === 404 ? '这篇房源帖子已下架或暂不可访问。' : (e as Error).message
  } finally {
    if (alive) detailBusy.value = false
  }
}
async function loadSocial() {
  socialBusy.value = true
  socialError.value = ''
  try {
    const value = await request<PropertySocial>(`${endpoint}/social`, {}, Boolean(user.value))
    if (alive) social.value = value
  } catch (e) {
    if (alive) socialError.value = (e as Error).message
  } finally {
    if (alive) socialBusy.value = false
  }
}
function signedIn() {
  if (user.value) return true
  void router.push({ path: '/login', query: { redirect: `/find?homePost=${props.property.id}` } })
  return false
}
async function react(kind: 'like' | 'favorite') {
  if (actionBusy.value || !social.value || !signedIn()) return
  actionBusy.value = true
  actionError.value = ''
  try {
    const enabled = kind === 'like' ? social.value.liked : social.value.favorited
    const value = await request<PropertySocial>(`${endpoint}/${kind}`, { method: enabled ? 'DELETE' : 'PUT' })
    if (alive) social.value = value
  } catch (e) {
    if (alive) actionError.value = (e as Error).message
  } finally {
    if (alive) actionBusy.value = false
  }
}
function writeComment() {
  void discussion.value?.focus()
}
function changeImage(step: number) {
  const count = property.value.photoFileIds.length
  if (count) selectedImage.value = (selectedImage.value + step + count) % count
}
function imageKeys(event: KeyboardEvent) {
  if (event.key === 'Tab' && dialog.value) {
    const targets = [
      ...dialog.value.querySelectorAll<HTMLElement>(
        'a[href], button:not(:disabled), textarea:not(:disabled), [tabindex="0"]',
      ),
    ].filter((element) => element.getClientRects().length > 0)
    const first = targets[0],
      last = targets.at(-1)
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault()
      last?.focus()
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault()
      first?.focus()
    }
    return
  }
  if ((event.target as HTMLElement).closest('input, textarea, select, [contenteditable]')) return
  if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
    event.preventDefault()
    changeImage(event.key === 'ArrowLeft' ? -1 : 1)
  }
}
function backdropClick(event: MouseEvent) {
  if (event.target !== dialog.value || !dialog.value) return
  const box = dialog.value.getBoundingClientRect()
  if (
    event.clientX < box.left ||
    event.clientX > box.right ||
    event.clientY < box.top ||
    event.clientY > box.bottom
  )
    emit('close')
}
onMounted(() => {
  dialog.value?.showModal()
  void Promise.allSettled([loadDetail(), loadSocial()])
})
onBeforeUnmount(() => {
  alive = false
  dialog.value?.close()
})
</script>

<template>
  <dialog
    ref="dialog"
    class="property-post-dialog"
    aria-labelledby="property-post-title"
    :aria-label="property.title"
    @cancel.prevent="emit('close')"
    @click="backdropClick"
    @keydown="imageKeys"
  >
    <button class="post-close" aria-label="关闭帖子详情" autofocus @click="emit('close')">
      <OutlineIcon name="close" :size="21" />
    </button>
    <section class="post-media" aria-label="帖子图片">
      <img
        v-if="currentImage && !failedImages.has(currentImage)"
        :src="`/api/files/${currentImage}/content`"
        :alt="`${property.title}，第 ${selectedImage + 1} 张图片`"
        @error="failedImages.add(currentImage!)"
      />
      <div v-else class="post-photo-placeholder">
        <OutlineIcon name="home" :size="48" /><span>暂无可用图片</span>
      </div>
      <template v-if="property.photoFileIds.length > 1">
        <button class="post-image-prev" aria-label="上一张图片" @click="changeImage(-1)">
          <OutlineIcon name="previous" :size="22" />
        </button>
        <button class="post-image-next" aria-label="下一张图片" @click="changeImage(1)">
          <OutlineIcon name="next" :size="22" />
        </button>
        <div class="post-image-dots" aria-label="选择帖子图片">
          <button
            v-for="(id, index) in property.photoFileIds"
            :key="id"
            :aria-label="`查看第 ${index + 1} 张图片`"
            :aria-pressed="selectedImage === index"
            @click="selectedImage = index"
          ></button>
        </div>
      </template>
      <span v-if="property.photoFileIds.length" class="post-image-count"
        >{{ selectedImage + 1 }} / {{ property.photoFileIds.length }}</span
      >
    </section>
    <div class="post-detail">
      <header class="post-owner">
        <UserAvatar
          v-if="social"
          :user-id="social.owner.userId"
          :name="social.owner.username || social.owner.displayName"
        /><span v-else class="post-avatar owner-avatar" aria-hidden="true">房</span>
        <div>
          <strong>{{ ownerName }}</strong
          ><span class="post-owner-label"
            >房东<span v-if="social?.owner.bio"> · {{ social.owner.bio }}</span></span
          >
        </div>
        <FollowButton v-if="social" :user-id="social.owner.userId" />
        <RouterLink :to="`/homes/${property.id}`" class="post-property-link">查看完整房源</RouterLink>
      </header>
      <PostComments
        ref="discussion"
        :endpoint="endpoint"
        :redirect="`/find?homePost=${property.id}`"
        :author-id="social?.owner.userId"
        :disabled="Boolean(detailError)"
        @count="
          (value) => {
            if (social) social.commentCount = value
          }
        "
      >
        <div v-if="detailError" class="post-load-error" role="alert">
          <p>{{ detailError }}</p>
          <button @click="loadDetail">重新加载帖子</button>
        </div>
        <article v-else class="post-article" :aria-busy="detailBusy">
          <h2 id="property-post-title">{{ property.title }}</h2>
          <p class="post-body">
            {{ property.description || '房东尚未补充文字说明，可查看图片或完整房源了解更多。' }}
          </p>
          <div class="post-house-summary">
            <span>{{ property.city }} · {{ property.district }} · {{ property.community }}</span
            ><strong v-if="price"
              >¥{{ price.amount }}<small v-if="price.from">起</small><small>/月</small></strong
            >
          </div>
          <div class="post-article-meta">
            <span>{{ property.rentalMode === 'WHOLE' ? '整套出租' : '独立房间' }}</span
            ><time v-if="property.updatedAt">{{ localTime(property.updatedAt) }}</time>
          </div>
        </article>
      </PostComments>
      <footer class="post-interactions">
        <div v-if="socialError" class="post-action-error" role="alert">
          {{ socialError }}<button @click="loadSocial">重试互动信息</button>
        </div>
        <p v-if="actionError" class="post-action-error" role="alert">{{ actionError }}</p>
        <div class="post-action-buttons">
          <button
            :aria-label="social?.liked ? '取消点赞' : '点赞'"
            :aria-pressed="social?.liked ?? false"
            :disabled="actionBusy || socialBusy || !social || Boolean(detailError)"
            @click="react('like')"
          >
            <OutlineIcon name="heart" :size="24" /><span>{{ social?.likeCount ?? '—' }}</span>
          </button>
          <button
            :aria-label="social?.favorited ? '取消收藏' : '收藏'"
            :aria-pressed="social?.favorited ?? false"
            :disabled="actionBusy || socialBusy || !social || Boolean(detailError)"
            @click="react('favorite')"
          >
            <OutlineIcon name="star" :size="24" /><span>{{ social?.favoriteCount ?? '—' }}</span>
          </button>
          <button aria-label="写评论" :disabled="Boolean(detailError)" @click="writeComment">
            <OutlineIcon name="comment" :size="24" /><span>{{ social?.commentCount ?? 0 }}</span>
          </button>
        </div>
      </footer>
    </div>
  </dialog>
</template>
