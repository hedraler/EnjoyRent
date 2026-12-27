<script setup lang="ts">
import '../post-compose.css'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { hasRole, post, request, user } from '../api'
import { emptyPage, type Cooperation, type Post } from '../journey'
import type { Page, Property } from '../types'
import type { PropertySummary } from '../creator-management'
import FileUploader from '../components/FileUploader.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PostCard from '../components/PostCard.vue'
import UnsavedChanges from '../components/UnsavedChanges.vue'
import RegionPicker from '../components/RegionPicker.vue'
import { currentRegion, type Region } from '../location'
const props = withDefaults(defineProps<{ promotionOnly?: boolean }>(), { promotionOnly: false })
const region = ref<Region>({ province: '', city: '', district: '' })
const completeRegion = computed(() => {
  const { province, city, district } = region.value
  return !!(province.trim() && city.trim() && district.trim())
})
const locating = ref(false),
  locationNotice = ref('')
let locationRun = 0
let active = true
function cancelLocation() {
  locationRun++
  locating.value = false
  locationNotice.value = ''
}
onBeforeUnmount(() => {
  active = false
  cancelLocation()
})
async function locate() {
  const run = ++locationRun
  locating.value = true
  locationNotice.value = ''
  try {
    const { province, city, district } = await currentRegion()
    if (run !== locationRun) return
    region.value = { province: province.trim(), city: city.trim(), district: district.trim() }
    locationNotice.value = completeRegion.value
      ? '已填入定位地区，请核对后发布。'
      : '定位结果缺少地区信息，请补全省市区后发布。'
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
const photoLimit = 9
const published = ref(false)
const dirty = computed(() => !published.value && !!(title.value || body.value || photos.value.length ||
  uploading.value || cooperationId.value || region.value.province || region.value.city || region.value.district))
const titleLimit = 100
const bodyLimit = 5000
const isCreator = computed(() => hasRole('CREATOR'))
const isPromotion = computed(() => props.promotionOnly || cooperationId.value !== null)
function isEligible(coop: Cooperation) {
  return (
    coop.creatorUserId === user.value?.id &&
    coop.status === 'ACTIVE' &&
    Date.parse(coop.expiresAt) > Date.now()
  )
}
const eligibleCooperations = computed(() => coops.value.items.filter(isEligible))
const selectedCooperation = computed(() =>
  eligibleCooperations.value.find((coop) => coop.id === cooperationId.value),
)
const linkedProperty = ref<Property | null>(null)
const propertyNotice = ref('')

// 房源图片仅用于展示。提交时只发送作者自己上传的文件 ID。
watch(selectedCooperation, async (coop, _, onCleanup) => {
  let current = true
  onCleanup(() => {
    current = false
  })
  cancelLocation()
  linkedProperty.value = null
  propertyNotice.value = ''
  if (!coop) return
  propertyNotice.value = '正在读取房源图片和地区…'
  try {
    const unit = await request<PropertySummary>(`/api/creator/units/${coop.unitId}`)
    if (!current) return
    if (!unit?.propertyId) throw new Error('房源暂不可用')
    const property = await request<Property>(`/api/properties/${unit.propertyId}`, {}, false)
    if (current) {
      linkedProperty.value = property
      propertyNotice.value = ''
    }
  } catch {
    if (current) propertyNotice.value = '暂时无法预览房源图片和地区，发布时将读取关联房源信息。'
  }
})
const preview = computed(() => {
  if (!user.value) return null
  const property = linkedProperty.value
  return {
    title: title.value.trim() || '帖子标题',
    body: body.value.trim() || '你写下的正文会显示在这里。',
    photoFileIds: photos.value.length ? photos.value : (property?.photoFileIds ?? []),
    authorUserId: user.value.id,
    authorUsername: user.value.username,
    cooperationId: cooperationId.value,
    cardActive: !!selectedCooperation.value,
    province: isPromotion.value ? property?.province : region.value.province,
    city: isPromotion.value ? property?.city : region.value.city,
    district: isPromotion.value ? property?.district : region.value.district,
  }
})
const canPublish = computed(
  () =>
    !busy.value &&
    !uploading.value &&
    !!title.value.trim() &&
    !!body.value.trim() &&
    (isPromotion.value ? !!selectedCooperation.value : completeRegion.value),
)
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
  if (!canPublish.value) return
  busy.value = true
  error.value = ''
  try {
    if (cooperationId.value && !(selectedCooperation.value && isEligible(selectedCooperation.value)))
      throw new Error('所选合作已失效，请重新选择已授权的房源')
    const result = await post<Post>(props.promotionOnly ? '/api/creator/posts' : '/api/posts', {
      title: title.value.trim(),
      body: body.value.trim(),
      photoFileIds: photos.value,
      cooperationId: hasRole('CREATOR') ? cooperationId.value : null,
      ...(isPromotion.value ? { province: '', city: '', district: '' } : region.value),
    })
    published.value = true
    if (active) await router.push(`/posts/${result.id}`)
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="compose-page">
    <UnsavedChanges :dirty="dirty" :saving="busy" />
    <header class="compose-header">
      <div>
        <h1>{{ promotionOnly ? '发布推广帖' : '发布帖子' }}</h1>
        <p>
          {{
            isPromotion
              ? '标题和正文必填，地区使用关联房源的信息，图片选填。'
              : '标题、正文和所在地区必填，图片选填。'
          }}
        </p>
      </div>
      <div class="compose-tools">
        <RouterLink :to="isCreator ? '/creator/posts' : '/me'" class="compose-manage">
          <OutlineIcon name="library" :size="17" />管理我的帖子
        </RouterLink>
      </div>
    </header>
    <div class="compose-columns">
      <form @submit.prevent="publish">
        <fieldset class="compose-fields" :disabled="busy" aria-label="编辑帖子">
          <section aria-labelledby="compose-photos-heading">
            <div class="compose-section-heading">
              <h2 id="compose-photos-heading">帖子图片</h2>
              <span class="compose-count"
                ><strong>{{ photos.length }}</strong> / {{ photoLimit }} 张</span
              >
            </div>
            <FileUploader
              v-model="photos"
              thumbnails
              purpose="PUBLIC_IMAGE"
              label="添加图片"
              :max="photoLimit"
              @busy="uploading = $event"
            />
          </section>
          <section class="compose-manuscript" aria-label="编辑文字">
            <div class="compose-title-field">
              <div class="compose-field-heading">
                <label for="compose-title">标题</label>
                <span class="compose-count">{{ title.length }} / {{ titleLimit }}</span>
              </div>
              <input
                id="compose-title"
                v-model="title"
                required
                :maxlength="titleLimit"
                placeholder="为帖子取个标题"
              />
            </div>
            <div class="compose-body-field">
              <div class="compose-field-heading">
                <label for="compose-body">正文</label>
                <span class="compose-count">{{ body.length }} / {{ bodyLimit }}</span>
              </div>
              <textarea
                id="compose-body"
                v-model="body"
                required
                :maxlength="bodyLimit"
                placeholder="写下你的租住体验…"
              />
            </div>
          </section>
          <section class="compose-region" aria-labelledby="compose-region-heading">
            <div class="compose-section-heading">
              <h2 id="compose-region-heading">{{ isPromotion ? '推广房源' : '所在地区' }}</h2>
              <div class="compose-region-tools">
                <label v-if="isCreator" class="compose-cooperation">
                  关联推广房源
                  <select v-model="cooperationId" :required="promotionOnly" aria-label="关联推广房源">
                    <option :value="null" :disabled="promotionOnly">
                      {{ promotionOnly ? '请选择已授权的推广房源' : '普通用户帖，不关联房源' }}
                    </option>
                    <option v-for="coop in eligibleCooperations" :key="coop.id" :value="coop.id">
                      出租对象 #{{ coop.unitId }}
                    </option>
                  </select>
                </label>
                <button
                  v-if="!isPromotion"
                  type="button"
                  class="compose-locate"
                  :disabled="locating"
                  @click="locate"
                >
                  <OutlineIcon name="locate" :size="16" />{{ locating ? '定位中…' : '使用当前位置' }}
                </button>
              </div>
            </div>
            <template v-if="isPromotion">
              <p class="compose-property-hint">
                图片选填，未上传时使用关联房源照片；地区使用关联房源的信息。
              </p>
              <p v-if="propertyNotice" role="status" class="hint">{{ propertyNotice }}</p>
              <p v-if="promotionOnly && !eligibleCooperations.length" class="hint">
                暂无可发布的已授权房源。<RouterLink to="/creator/cooperations">前往推广合作</RouterLink>
              </p>
            </template>
            <template v-else>
              <RegionPicker
                v-model="region"
                class="compose-region-fields"
                required
                @update:model-value="cancelLocation"
              />
              <p v-if="locationNotice" role="status" class="hint">{{ locationNotice }}</p>
            </template>
          </section>
          <p v-if="error" role="alert" class="alert">{{ error }}</p>
          <footer class="compose-actions">
            <span><OutlineIcon name="globe" :size="16" />发布后公开可见</span>
            <button type="submit" class="compose-publish" :disabled="!canPublish">
              <OutlineIcon name="send" :size="18" />{{
                busy ? '发布中…' : promotionOnly ? '发布推广帖' : '发布帖子'
              }}
            </button>
          </footer>
        </fieldset>
      </form>
      <figure class="compose-preview" aria-labelledby="compose-preview-heading">
        <div class="compose-board">
          <header>
            <h2 id="compose-preview-heading"><OutlineIcon name="frame" :size="19" />首页卡片预览</h2>
            <span class="compose-live">实时更新</span>
          </header>
          <div class="compose-mount">
            <div class="compose-proof"><PostCard v-if="preview" :post="preview" /></div>
          </div>
        </div>
        <figcaption>
          <OutlineIcon name="info" :size="15" />{{
            preview?.photoFileIds.length
              ? '图文帖在首页最多显示三行正文，点开可阅读全文。'
              : '纯文字帖在首页最多显示八行正文，点开可阅读全文。'
          }}
        </figcaption>
      </figure>
    </div>
  </section>
</template>
