<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { recordClick } from '../promotion-clicks'
import { unitPath } from '../unit-details'
import { hasViewed } from '../browsing'
import type { Post } from '../journey'
import { money, rentalModeName } from '../types'
import OutlineIcon from './OutlineIcon.vue'
import UserAvatar from './UserAvatar.vue'

const props = defineProps<{ post: Post; loadImmediately: boolean }>()
const emit = defineEmits<{ open: [id: number] }>()
const author = computed(() => props.post.authorUsername?.trim() || '未命名用户')
const cover = computed(() => props.post.photoFileIds[0])
// 原生 lazy 在手机上可能提前数屏下载。首批直接给出图片，其余接近滚动区再交给浏览器选图。
const photo = ref<HTMLElement | null>(null)
const loadCover = ref(props.loadImmediately || typeof IntersectionObserver !== 'function')
let observer: IntersectionObserver | undefined
onMounted(() => {
  if (loadCover.value || !photo.value) return
  observer = new IntersectionObserver((entries) => {
    if (!entries.some(entry => entry.isIntersecting)) return
    loadCover.value = true
    observer?.disconnect()
    observer = undefined
  }, { root: photo.value.closest('.find-page'), rootMargin: '288px 0px' })
  observer.observe(photo.value)
})
const failedCover = ref<number>()
const originalOnly = ref<number>()
const coverSet = computed(() => {
  const id = cover.value
  if (!id || originalOnly.value === id) return undefined
  return [384, 512, 768, 1024].map(w => '/api/files/' + id + '/content?width=' + w + ' ' + w + 'w').join(', ')
})
function coverError(event: Event) {
  const image = event.currentTarget as HTMLImageElement
  if (image.currentSrc.includes('?width=') && originalOnly.value !== cover.value) originalOnly.value = cover.value
  else failedCover.value = cover.value
}
const mode = computed(() => rentalModeName[props.post.rentalMode || ''])
const postRead = computed(() => props.post.postViewed || hasViewed('posts', props.post.id))
const homeRead = computed(() => props.post.propertyViewed || hasViewed('properties', props.post.propertyId))
const router = useRouter()
const href = computed(() => props.post.propertyId && props.post.unitId ? unitPath(props.post.propertyId, props.post.unitId) : null)
const opening = ref(false), openError = ref('')
let active = true
onBeforeUnmount(() => {
  active = false
  observer?.disconnect()
})
async function visit(event: MouseEvent) {
  if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || !href.value) return
  event.preventDefault()
  if (opening.value) return
  opening.value = true
  openError.value = ''
  try {
    if (props.post.unitId) recordClick(props.post.id, props.post.unitId)
    if (active) await router.push(href.value)
  } catch (e) {
    openError.value = (e as Error).message
  } finally { opening.value = false }
}
</script>

<template>
  <article class="find-unit" :class="{ 'find-unit-read': postRead }">
    <div ref="photo" class="find-unit-photo">
      <img
        v-if="loadCover && cover && cover !== failedCover"
        :key="cover"
        sizes="auto, (max-width: 720px) calc(100vw - 28px), (max-width: 1023px) calc(50vw - 28px), (max-width: 1340px) 28vw, 445px"
        :srcset="coverSet"
        :src="`/api/files/${cover}/content`"
        alt=""
        loading="lazy"
        decoding="async"
        @error="coverError"
      />
      <span v-else-if="!cover || cover === failedCover" class="find-photo-empty">图片暂不可用</span>
      <span v-if="mode" class="find-unit-mode">{{ mode }}</span>
      <span v-if="homeRead" class="find-unit-visited">浏览过此房</span>
    </div>
    <div class="find-unit-info">
      <h3>
        <a v-if="href"
          class="find-unit-open"
          :href="href" @click="visit"
          :aria-label="`查看单元：${post.community} · ${post.unitName}`"
          :aria-describedby="`unit-facts-${post.id} unit-footer-${post.id}`"
          :title="post.community"
        >
          {{ post.community || '小区待补充' }}
        </a><span v-else>{{ post.community || '小区待补充' }}</span>
      </h3>
      <div :id="`unit-facts-${post.id}`" class="find-unit-facts">
        <span class="find-unit-place"
          ><OutlineIcon name="pin" :size="14" /><span :title="post.district">{{
            post.district || '区县待补充'
          }}</span></span
        >
        <span class="find-unit-name" :title="post.unitName">{{ post.unitName || '单元待补充' }}</span>
        <span class="find-unit-area">{{ post.unitArea == null ? '面积待补充' : `${post.unitArea} m²` }}</span>
      </div>
      <button type="button" class="find-post-title" :title="post.title" :aria-label="`阅读帖子：${post.title}`"
        aria-haspopup="dialog" @click="emit('open', post.id)">{{ post.title }}</button>
      <span v-if="openError" class="find-open-error" role="alert">{{ openError }}</span>
      <div :id="`unit-footer-${post.id}`" class="find-unit-footer">
        <span v-if="post.monthlyRentFen != null" class="find-price"
          ><span>¥</span><strong>{{ money(post.monthlyRentFen) }}</strong
          ><small>/ 月</small></span
        >
        <span v-else class="find-price-missing">租金待补充</span>
        <span class="find-byline">
          <UserAvatar :user-id="post.authorUserId" :name="author" :linked="false" />
          <span :title="author">{{ author }}</span>
        </span>
      </div>
    </div>
  </article>
</template>
