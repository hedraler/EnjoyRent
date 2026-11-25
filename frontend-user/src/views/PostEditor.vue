<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { hasRole, post, request, user } from '../api'
import { emptyPage, type Cooperation, type Post } from '../journey'
import { type Page } from '../types'
import FileUploader from '../components/FileUploader.vue'
import { currentRegion } from '../location'
const province = ref(''),
  city = ref(''),
  district = ref(''),
  locating = ref(false),
  locationNotice = ref('')
let locationRun = 0
function cancelLocation() {
  locationRun++
  locating.value = false
}
onBeforeUnmount(cancelLocation)
async function locate() {
  const run = ++locationRun
  locating.value = true
  try {
    const region = await currentRegion()
    if (run !== locationRun) return
    province.value = region.province
    city.value = region.city
    district.value = region.district
    locationNotice.value = '已填入定位地区，请核对后发布。'
  } catch (e) {
    if (run === locationRun) locationNotice.value = (e as Error).message
  } finally {
    if (run === locationRun) locating.value = false
  }
}
const router = useRouter(),
  title = ref(''),
  body = ref(''),
  photos = ref<number[]>([]),
  cooperationId = ref<number | null>(null),
  coops = ref(emptyPage<Cooperation>()),
  busy = ref(false),
  uploading = ref(false),
  error = ref('')
onMounted(async () => {
  if (hasRole('CREATOR')) {
    try {
      coops.value = await request<Page<Cooperation>>('/api/cooperations?size=50&perspective=creator')
    } catch (e) {
      error.value = (e as Error).message
    }
  }
})
/** 普通帖子不要求创作者身份，关联推广卡必须是本人的有效合作。 */
async function publish() {
  if (busy.value || uploading.value) return
  busy.value = true
  error.value = ''
  try {
    if (cooperationId.value && !photos.value.length) throw new Error('推广帖至少需要一张图片')
    const result = await post<Post>('/api/posts', {
      title: title.value.trim(),
      body: body.value.trim(),
      photoFileIds: photos.value,
      cooperationId: hasRole('CREATOR') ? cooperationId.value : null,
      province: province.value.trim(),
      city: city.value.trim(),
      district: district.value.trim(),
    })
    await router.push(`/posts/${result.id}`)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="container page narrow">
    <header class="page-heading">
      <div>
        <h1>发布帖子</h1>
        <p class="muted">分享租住体验、生活日常，或发布已授权的推广内容。</p>
      </div>
      <RouterLink :to="hasRole('CREATOR') ? '/creator' : '/me'">管理我的帖子</RouterLink>
    </header>
    <p v-if="error" role="alert" class="alert">{{ error }}</p>
    <form class="panel form-stack" @submit.prevent="publish">
      <label>标题<input v-model="title" required maxlength="100" /></label
      ><label>分享内容<textarea v-model="body" required maxlength="5000" rows="7"></textarea></label
      ><FileUploader
        v-model="photos"
        purpose="PUBLIC_IMAGE"
        label="公开帖子图片"
        :max="9"
        @busy="uploading = $event"
      /><label v-if="hasRole('CREATOR')"
        >关联推广房源<select v-model="cooperationId">
          <option :value="null">普通用户帖，不关联房源</option>
          <option
            v-for="coop in coops.items.filter(
              (c) =>
                c.creatorUserId === user?.id &&
                c.status === 'ACTIVE' &&
                new Date(c.expiresAt).getTime() > Date.now(),
            )"
            :key="coop.id"
            :value="coop.id"
          >
            出租对象 #{{ coop.unitId }}
          </option>
        </select></label
      >
      <p v-if="cooperationId" class="hint">推广帖至少上传一张图片；地区使用关联房源的信息。</p>
      <fieldset v-else class="post-region-fields" @input="cancelLocation">
        <legend>帖子所在地区</legend>
        <div class="form-grid">
          <label>省份<input v-model="province" required maxlength="50" placeholder="如：浙江省" /></label>
          <label>城市<input v-model="city" required maxlength="50" placeholder="如：杭州市" /></label>
          <label>区县<input v-model="district" required maxlength="50" placeholder="如：西湖区" /></label>
        </div>
        <button type="button" class="secondary" :disabled="locating" @click="locate">
          {{ locating ? '定位中…' : '使用当前位置' }}
        </button>
        <p v-if="locationNotice" role="status" class="hint">{{ locationNotice }}</p>
      </fieldset>
      <p v-if="!hasRole('CREATOR')" class="hint">
        普通发帖无需创作者身份。<RouterLink to="/creator-application">申请成为创作者</RouterLink
        >后可申请推广合作。
      </p>
      <button
        :disabled="busy || uploading || !title.trim() || !body.trim() || (!!cooperationId && !photos.length)"
      >
        {{ busy ? '发布中…' : '发布帖子' }}
      </button>
    </form>
  </section>
</template>
