<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, user } from '../api'
import { toFen, type Post } from '../journey'
import type { Page, Property } from '../types'
import { currentRegion } from '../location'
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
function routeFilters(): FindFilters {
  const values = empty()
  for (const key of Object.keys(values) as (keyof FindFilters)[]) {
    const value = route.query[key]
    if (typeof value === 'string') values[key] = value.trim()
  }
  if (!['latest', 'rentAsc', 'rentDesc'].includes(values.sort)) values.sort = 'latest'
  return values
}
const form = ref(routeFilters()),
  applied = ref(empty())
const result = ref<Page<Post>>({ items: [], page: 1, size: 12, total: 0 })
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
const filtered = computed(() => Object.entries(applied.value).some(([key, value]) => key !== 'sort' && value))
const resultTitle = computed(
  () => `${applied.value.city.replace(/市$/, '') || applied.value.province}可租房源`,
)

async function load(page = 1, filters: FindFilters = applied.value) {
  const current = ++generation
  const submitted = { ...filters }
  for (const key of Object.keys(submitted) as (keyof FindFilters)[]) submitted[key] = submitted[key].trim()
  lastAttempt = { page, filters: submitted }
  busy.value = true
  error.value = ''
  try {
    const { minRent, maxRent, sort, ...fields } = submitted
    const query = new URLSearchParams({ ...fields, page: String(page), size: '12' })
    if (sort !== 'latest') query.set('sort', sort)
    if (minRent) query.set('minRentFen', String(toFen(minRent)))
    if (maxRent) query.set('maxRentFen', String(toFen(maxRent)))
    if (minRent && maxRent && toFen(minRent) > toFen(maxRent)) throw new Error('最低月租不能大于最高月租')
    const data = await request<Page<Post>>(`/api/discovery/posts?${query}`)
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
async function applyFilters(reset = false) {
  const filters = { ...form.value }
  rememberFindRegion(filters)
  const linked = routeFilters()
  const regionKeys = ['province', 'city', 'district'] as const
  const changedLinkedRegion =
    regionKeys.some((key) => linked[key]) && regionKeys.some((key) => linked[key] !== filters[key])
  const changedLinkedSort = !!route.query.sort && linked.sort !== filters.sort
  if (changedLinkedRegion || changedLinkedSort || (reset && Object.keys(linked).some(key => route.query[key]))) {
    // 更新当前链接，刷新时不会用旧地区覆盖刚提交的选择。新路由实例负责查询一次。
    const query = { ...route.query }
    for (const key of Object.keys(filters) as (keyof FindFilters)[]) {
      const value = filters[key].trim()
      if (value && !(key === 'sort' && value === 'latest')) query[key] = value
      else delete query[key]
    }
    await router.replace({ path: route.path, query, hash: route.hash })
  } else {
    await load(1, filters)
  }
}
function submitFilters() {
  cancelLocation()
  void applyFilters()
}
function clearFilters() {
  cancelLocation()
  form.value = empty()
  void applyFilters(true)
}
async function locate() {
  const run = ++locationRun
  locating.value = true
  locationNotice.value = '正在获取当前位置…'
  try {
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
watch(
  () => user.value?.id,
  () => {
    result.value.items = []
    close()
    void load(1)
  },
)
onMounted(() => {
  const { region, autoLocate } = enterFind(form.value)
  Object.assign(form.value, region)
  void load(1, form.value)
  if (autoLocate) void locate()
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
      @edit="cancelLocation"
      @apply="submitFilters"
      @reset="clearFilters"
      @locate="locate"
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
        <span class="find-count" role="status">{{ busy ? '正在查找…' : `共 ${result.total} 篇推广帖` }}</span>
        <select class="find-sort" aria-label="房源排序" v-model="form.sort" @change="submitFilters">
          <option value="latest">最新发布</option>
          <option value="rentAsc">月租从低到高</option>
          <option value="rentDesc">月租从高到低</option>
        </select>
      </div>
      <div v-if="error" class="browse-state" role="alert">
        <p>{{ error }}</p>
        <button class="secondary" @click="load(lastAttempt.page, lastAttempt.filters)">重新加载</button>
      </div>
      <div v-else-if="busy" class="find-grid" aria-label="正在加载房源" aria-busy="true">
        <div v-for="n in 6" :key="n" class="find-unit find-skeleton" aria-hidden="true"></div>
      </div>
      <div v-else-if="!result.items.length" class="browse-state">
        <OutlineIcon name="home" :size="40" />
        <h2>没有符合条件的推广帖</h2>
        <p>可以调整地区或租金范围，再找找看。</p>
        <button v-if="filtered" class="secondary" @click="clearFilters">清除筛选条件</button>
      </div>
      <section v-else class="find-grid" aria-labelledby="find-result-title">
        <FindUnitCard v-for="item in result.items" :key="item.id" :post="item" @open="open" />
      </section>
      <PaginationBar
        v-if="!busy && !error"
        :page="result.page"
        :size="result.size"
        :total="result.total"
        @change="load"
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
