<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { useRouter } from 'vue-router'
import { post as record, user } from '../api'
import { unitPath } from '../unit-details'
import { hasViewed } from '../browsing'
import type { Post } from '../journey'
import { money, rentalModeName } from '../types'
import OutlineIcon from './OutlineIcon.vue'
import UserAvatar from './UserAvatar.vue'

const props = defineProps<{ post: Post }>()
const emit = defineEmits<{ open: [id: number] }>()
const author = computed(() => props.post.authorUsername?.trim() || '未命名用户')
const cover = computed(() => props.post.photoFileIds[0])
const failedCover = ref<number>()
const mode = computed(() => rentalModeName[props.post.rentalMode || ''])
const postRead = computed(() => props.post.postViewed || hasViewed('posts', props.post.id))
const homeRead = computed(() => props.post.propertyViewed || hasViewed('properties', props.post.propertyId))
const router = useRouter()
const href = computed(() => props.post.propertyId && props.post.unitId ? unitPath(props.post.propertyId, props.post.unitId) : null)
const opening = ref(false), openError = ref('')
let active = true
onBeforeUnmount(() => { active = false })
async function visit(event: MouseEvent) {
  if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || !href.value) return
  event.preventDefault()
  if (opening.value) return
  opening.value = true
  openError.value = ''
  try {
    if (user.value) await record(`/api/posts/${props.post.id}/touch`, {})
    if (active) await router.push(href.value)
  } catch (e) {
    openError.value = (e as Error).message
  } finally { opening.value = false }
}
</script>

<template>
  <article class="find-unit" :class="{ 'find-unit-read': postRead }">
    <div class="find-unit-photo">
      <img
        v-if="cover && cover !== failedCover"
        :src="`/api/files/${cover}/content`"
        alt=""
        loading="lazy"
        @error="failedCover = cover"
      />
      <span v-else class="find-photo-empty">图片暂不可用</span>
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
