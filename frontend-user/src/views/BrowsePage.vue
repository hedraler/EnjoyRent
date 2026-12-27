<script setup lang="ts">
import '../find.css'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request } from '../api'
import type { PostPage } from '../journey'
import { rentRange } from '../find-rent'
import type { Property } from '../types'
import { checkLocation, currentRegion, locationDisabled } from '../location'
import { enterFind, rememberFindRegion } from '../find-region-session'
import PaginationBar from '../components/PaginationBar.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import FindToolbar, { type FindFilters } from '../components/FindToolbar.vue'
import FindUnitCard from '../components/FindUnitCard.vue'
import PostDetail from '../components/PostDetail.vue'
import PropertyPostDialog from '../components/PropertyPostDialog.vue'

const empty = (): FindFilters => ({
  province: '',
  city: '',
  district: '',
  rentalMode: '',
  minRent: '',
  maxRent: '',
  sort: 'latest',
})
const route = useRoute()
const router = useRouter()
const linkedRent = computed(() => rentRange(route.query.minRent, route.query.maxRent))
function routeFilters(): FindFilters {
  const values = empty()
  for (const key of Object.keys(values) as (keyof FindFilters)[]) {
    const value = route.query[key]
    if (typeof value === 'string') values[key] = value.trim()
  }
  values.minRent = linkedRent.value.minRent
  values.maxRent = linkedRent.value.maxRent
  if (!['latest', 'rentAsc', 'rentDesc'].includes(values.sort)) values.sort = 'latest'
  if (!['ROOM', 'WHOLE'].includes(values.rentalMode)) values.rentalMode = ''
  return values
}
function routePage() {
  const page = route.query.page
  return typeof page === 'string' && /^[1-9]\d{0,4}$/.test(page) && Number(page) <= 10000 ? Number(page) : 1
}
const form = ref(routeFilters()),
  applied = ref(empty())
const result = ref<PostPage>({ items: [], page: 1, size: 12, total: 0 })
const busy = ref(false),
  error = ref(''),
  locationNotice = ref(''),
  locating = ref(false)
const content = ref<HTMLElement | null>(null),
  dialog = ref<HTMLDialogElement | null>(null)
const selected = ref<number | null>(null),
  legacyProperty = ref<Property | null>(null)
const scrolled = ref(false)
let generation = 0,
  locationRun = 0,
  alive = true
let lastAttempt = { page: 1, filters: empty() }
let pending: AbortController | undefined
const filtered = computed(() => Object.entries(applied.value).some(([key, value]) => key !== 'sort' && value))
const resultTitle = computed(
  () => `${applied.value.city.replace(/市$/, '') || applied.value.province}可租房源`,
)

async function load(page = 1, filters: FindFilters = applied.value) {
  const current = ++generation
  pending?.abort()
  if (linkedRent.value.error) {
    busy.value = false
    error.value = ''
    return
  }
  pending = new AbortController()
  const submitted = { ...filters }
  for (const key of Object.keys(submitted) as (keyof FindFilters)[]) submitted[key] = submitted[key].trim()
  lastAttempt = { page, filters: submitted }
  busy.value = true
  error.value = ''
  try {
    const { province, city, district, rentalMode, sort } = submitted
    const query = new URLSearchParams({ province, city, district, rentalMode, page: String(page), size: '12', exactTotal: 'false' })
    if (sort !== 'latest') query.set('sort', sort)
    const rent = linkedRent.value
    if (rent.minRentFen !== undefined) query.set('minRentFen', String(rent.minRentFen))
    if (rent.maxRentFen !== undefined) query.set('maxRentFen', String(rent.maxRentFen))
    const data = await request<PostPage>(`/api/discovery/posts?${query}`, { signal: pending.signal })
    if (alive && current === generation) {
      result.value = data
      applied.value = submitted
      content.value?.scrollTo({ top: 0, behavior: 'instant' })
    }
  } catch (e) {
    if (alive && current === generation) error.value = (e as Error).message
  } finally {
    if (alive && current === generation) busy.value = false
  }
}
function cancelLocation() {
  locationNotice.value = ''
  locationRun++
  locating.value = false
}
async function applyFilters(page = 1, filters = form.value, rentChanged = false) {
  rememberFindRegion(filters)
  const query = { ...route.query }
  for (const key of Object.keys(filters) as (keyof FindFilters)[]) {
    // 只改排序或城市时，不得把链接中的错误预算静默放宽成不限。
    if (linkedRent.value.error && !rentChanged && (key === 'minRent' || key === 'maxRent')) continue
    const value = filters[key].trim()
    if (value && !(key === 'sort' && value === 'latest')) query[key] = value
    else delete query[key]
  }
  if (page > 1) query.page = String(page)
  else delete query.page
  const next = { path: route.path, query, hash: route.hash }
  // URL 变化时由监听器读取，避免一次筛选发两次请求。
  if (router.resolve(next).fullPath === route.fullPath) await load(page, filters)
  else await router.replace(next)
}
function submitFilters(rentChanged = false) {
  cancelLocation()
  void applyFilters(1, form.value, rentChanged)
}
function clearInvalidRent() {
  form.value = { ...form.value, minRent: '', maxRent: '' }
  submitFilters(true)
}
function clearFilters() {
  cancelLocation()
  form.value = empty()
  void applyFilters(1, form.value, true)
}
async function locate(checkOnly = false) {
  const run = ++locationRun
  locating.value = true
  locationNotice.value = checkOnly ? '正在检测定位服务…' : '正在获取当前位置…'
  try {
    if (checkOnly) {
      const enabled = await checkLocation()
      if (alive && run === locationRun)
        locationNotice.value = enabled ? '定位服务可用，点击「使用当前位置」即可定位。' : ''
      return
    }
    const region = await currentRegion()
    if (!alive || run !== locationRun) return
    // 默认按当前城市查询，桌面定位精度不一，区县由用户进一步选择。
    form.value = { ...form.value, province: region.province, city: region.city, district: '' }
    locationNotice.value = `当前位置：${region.province === region.city ? '' : region.province}${region.city}${region.district}，已按城市筛选${region.accuracy > 1000 ? '（定位精度较低，可手动调整）' : ''}`
    await applyFilters()
  } catch (e) {
    if (alive && run === locationRun) locationNotice.value = (e as Error).message
  } finally {
    if (alive && run === locationRun) locating.value = false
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
watch(() => route.fullPath, () => {
  if (!alive || route.path !== '/find') return
  form.value = routeFilters()
  rememberFindRegion(form.value)
  void load(routePage(), form.value)
})
onMounted(() => {
  const explicit = ['rentalMode', 'minRent', 'maxRent', 'sort', 'page'].some(key => key in route.query)
  const { region, autoLocate } = enterFind(form.value, explicit)
  const restored = region.province !== form.value.province || region.city !== form.value.city ||
    region.district !== form.value.district
  Object.assign(form.value, region)
  if (restored) void applyFilters(routePage(), form.value)
  else void load(routePage(), form.value)
  if (autoLocate && !locationDisabled.value) void locate()
  const id = Number(route.query.homePost)
  if (Number.isSafeInteger(id) && id > 0)
    void request<Property>(`/api/properties/${id}`, {}, false)
      .then((value) => {
        if (alive) legacyProperty.value = value
      })
      .catch(() => {
        if (alive) error.value = '这篇房源帖子已下架或暂不可访问。'
      })
})
onBeforeUnmount(() => {
  alive = false
  pending?.abort()
  generation++
  locationRun++
})
</script>
<template>
  <section
    ref="content"
    class="find-page"
    aria-label="找房结果"
    tabindex="0"
    @scroll="scrolled = !!content && content.scrollTop > 160"
  >
    <FindToolbar
      v-model="form"
      :locating="locating"
      :rent-issue="!!linkedRent.error"
      @edit="cancelLocation"
      @apply="submitFilters"
      @reset="clearFilters"
      @locate="locate()"
      @recheck="locate(true)"
    >
      <template #assistant>
        <RouterLink class="find-agent" to="/agent" aria-label="AI 找房">
          <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M3 12 11 5l3 2M5 11v8a1 1 0 0 0 1 1h10a1 1 0 0 0 1-1v-4M9 20v-6h4v6"/>
            <path d="M18 3q.5 4 4 4.5-3.5.5-4 4.5-.5-4-4-4.5Q17.5 7 18 3Z" fill="currentColor"/>
          </svg>
          AI 找房
        </RouterLink>
      </template>
    </FindToolbar>
    <div class="find-results">
      <div class="find-result-heading">
        <h2 id="find-result-title">{{ resultTitle }}</h2>
        <span v-if="locationNotice" class="find-location-notice" role="status">{{ locationNotice }}</span>
        <span v-else-if="locationDisabled" class="find-location-notice" role="status">自动定位尚未配置，请手动选择省市区。</span>
        <span v-if="!error && !linkedRent.error" class="find-count" role="status">
          {{ busy ? '正在查找…' : result.total == null ? '本页 ' + result.items.length + ' 篇推广帖' : '共 ' + result.total + ' 篇推广帖' }}
        </span>
        <select class="find-sort" aria-label="房源排序" v-model="form.sort" @change="submitFilters()">
          <option value="latest">最新发布</option>
          <option value="rentAsc">月租从低到高</option>
          <option value="rentDesc">月租从高到低</option>
        </select>
      </div>
      <div v-if="linkedRent.error" class="browse-state" role="alert">
        <p>{{ linkedRent.error }}</p>
        <button class="secondary" @click="clearInvalidRent">清除月租条件</button>
      </div>
      <div v-else-if="error" class="browse-state" role="alert">
        <p>{{ error }}</p>
        <button class="secondary" @click="load(lastAttempt.page, lastAttempt.filters)">重新加载</button>
      </div>
      <div v-else-if="busy" class="find-grid" aria-label="正在加载房源" aria-busy="true">
        <div v-for="n in 6" :key="n" class="find-unit find-skeleton" aria-hidden="true"></div>
      </div>
      <div v-else-if="!result.items.length && result.page > 1" class="browse-state">
        <h2>这一页没有推广帖了</h2>
        <button class="secondary" @click="applyFilters(1, applied)">返回第一页</button>
      </div>
      <div v-else-if="!result.items.length" class="browse-state">
        <OutlineIcon name="home" :size="40" />
        <h2>没有符合条件的推广帖</h2>
        <p>可以调整地区或租金范围，再找找看。</p>
        <button v-if="filtered" class="secondary" @click="clearFilters">清除筛选条件</button>
      </div>
      <section v-else class="find-grid" aria-labelledby="find-result-title">
        <FindUnitCard
          v-for="(item, index) in result.items"
          :key="item.id"
          :post="item"
          :load-immediately="index < 2"
          @open="open"
        />
      </section>
      <PaginationBar
        v-if="!busy && !error && !linkedRent.error"
        :page="result.page"
        :size="result.size"
        :total="result.total"
        :has-next="result.hasNext"
        @change="page => applyFilters(page, applied)"
      />
    </div>
    <button
      v-if="scrolled"
      class="discovery-back-top"
      aria-label="回到顶部"
      @click="content?.scrollTo({ top: 0, behavior: 'smooth' })"
    >
      <OutlineIcon name="up" :size="21" />
    </button>
    <dialog ref="dialog" class="feed-post-modal" aria-label="帖子详情" @cancel.prevent="close">
      <button class="post-close" aria-label="关闭帖子详情" @click="close">
        <OutlineIcon name="close" :size="20" /></button
      ><PostDetail v-if="selected" :key="selected" :id="selected" />
    </dialog>
    <PropertyPostDialog v-if="legacyProperty" :property="legacyProperty" @close="legacyProperty = null" />
  </section>
</template>
