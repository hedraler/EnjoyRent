<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { request, user } from '../api'
import { toFen, type Post } from '../journey'
import type { Page, Property } from '../types'
import { currentRegion } from '../location'
import PaginationBar from '../components/PaginationBar.vue'
import OutlineIcon from '../components/OutlineIcon.vue'
import PostCard from '../components/PostCard.vue'
import PostDetail from '../components/PostDetail.vue'
import PropertyPostDialog from '../components/PropertyPostDialog.vue'

type Filters = {
  province: string
  city: string
  district: string
  q: string
  rentalMode: string
  minRent: string
  maxRent: string
}
const empty = (): Filters => ({
  province: '',
  city: '',
  district: '',
  q: '',
  rentalMode: '',
  minRent: '',
  maxRent: '',
})
const route = useRoute()
function routeFilters(): Filters {
  const values = empty()
  for (const key of Object.keys(values) as (keyof Filters)[])
    if (typeof route.query[key] === 'string') values[key] = route.query[key] as string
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
let generation = 0,
  locationRun = 0,
  alive = true
let lastAttempt = { page: 1, filters: empty() }
const labels: Record<keyof Filters, string> = {
  province: '省份',
  city: '城市',
  district: '区县',
  q: '关键词',
  rentalMode: '租赁方式',
  minRent: '最低月租',
  maxRent: '最高月租',
}
const activeFilters = computed(() =>
  (Object.keys(applied.value) as (keyof Filters)[])
    .filter((key) => applied.value[key])
    .map((key) => ({
      key,
      label: labels[key],
      value: key === 'rentalMode' ? (applied.value[key] === 'WHOLE' ? '整租' : '分间') : applied.value[key],
    })),
)

async function load(page = 1, filters: Filters = applied.value) {
  const current = ++generation
  const submitted = Object.fromEntries(
    Object.entries(filters).map(([key, value]) => [key, String(value).trim()]),
  ) as Filters
  lastAttempt = { page, filters: submitted }
  busy.value = true
  error.value = ''
  try {
    const { minRent, maxRent, ...fields } = submitted
    const query = new URLSearchParams({ ...fields, page: String(page), size: '12' })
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
  if (locating.value) locationNotice.value = '已切换为手动地区筛选。'
  locationRun++
  locating.value = false
}
function search() {
  cancelLocation()
  void load(1, { ...form.value })
}
function clearFilters() {
  cancelLocation()
  form.value = empty()
  void load(1, form.value)
}
function removeFilter(key: keyof Filters) {
  cancelLocation()
  form.value = { ...applied.value, [key]: '' }
  void load(1, form.value)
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
    await load(1, { ...form.value })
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
watch(
  () => route.query,
  () => {
    cancelLocation()
    form.value = routeFilters()
    void load(1, form.value)
  },
)
onMounted(() => {
  void load(1, { ...form.value })
  if (!form.value.province && !form.value.city && !form.value.district) void locate()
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
  <section class="browse-page discovery-page">
    <header class="discovery-top">
      <form
        id="find-form"
        class="discovery-search feed-search"
        role="search"
        aria-label="搜索推广房源"
        @submit.prevent="search"
      >
        <label for="find-q" class="visually-hidden">帖子关键词</label>
        <input
          id="find-q"
          v-model="form.q"
          class="discovery-keyword"
          maxlength="100"
          placeholder="搜索房源标题、居住亮点"
          @input="cancelLocation"
        />
        <button class="discovery-search-button" :disabled="busy" aria-label="搜索房源">
          <OutlineIcon name="search" :size="20" />搜索
        </button>
      </form>
    </header>
    <div ref="content" class="discovery-content" role="region" aria-label="推荐内容" tabindex="0">
      <div class="find-location-row">
        <div>
          <h1>找一个喜欢的家</h1>
          <p role="status">{{ locationNotice || '按地区和租住条件，发现合适的推广房源。' }}</p>
        </div>
        <button class="secondary" :disabled="locating" @click="locate">
          {{ locating ? '定位中…' : '使用当前位置' }}
        </button>
      </div>
      <div class="find-filter-panel" aria-label="房源筛选" @input="cancelLocation" @change="cancelLocation">
        <label
          >省份<input v-model="form.province" form="find-form" maxlength="50" placeholder="如：浙江省"
        /></label>
        <label
          >城市<input v-model="form.city" form="find-form" maxlength="50" placeholder="如：杭州市"
        /></label>
        <label
          >区县<input v-model="form.district" form="find-form" maxlength="50" placeholder="不限区县"
        /></label>
        <label
          >租赁方式<select v-model="form.rentalMode" form="find-form">
            <option value="">不限</option>
            <option value="WHOLE">整租</option>
            <option value="ROOM">分间</option>
          </select></label
        >
        <label
          >最低月租（元）<input
            :value="form.minRent"
            @input="form.minRent = ($event.target as HTMLInputElement).value"
            form="find-form"
            type="number"
            min="0"
            max="1000000"
            step="0.01"
            placeholder="不限"
        /></label>
        <label
          >最高月租（元）<input
            :value="form.maxRent"
            @input="form.maxRent = ($event.target as HTMLInputElement).value"
            form="find-form"
            type="number"
            min="0"
            max="1000000"
            step="0.01"
            placeholder="不限"
        /></label>
        <button form="find-form" :disabled="busy">应用筛选</button>
      </div>
      <div v-if="activeFilters.length" class="browse-filters" aria-label="当前搜索条件">
        <button
          v-for="filter in activeFilters"
          :key="filter.key"
          class="filter-chip"
          :aria-label="`移除${filter.label}条件：${filter.value}`"
          @click="removeFilter(filter.key)"
        >
          {{ filter.label }}：{{ filter.value }}<OutlineIcon name="close" :size="14" />
        </button>
        <button class="browse-clear" @click="clearFilters">清除全部</button>
      </div>
      <div class="discovery-feed-heading">
        <div class="discovery-feed-title">
          <h2>为你发现</h2>
          <span>每一篇推广，都关联一处可租的好房</span>
        </div>
        <p class="browse-count" role="status">{{ busy ? '正在查找…' : `找到 ${result.total} 篇推广帖` }}</p>
      </div>
      <div v-if="error" class="browse-state" role="alert">
        <p>{{ error }}</p>
        <button class="secondary" @click="load(lastAttempt.page, lastAttempt.filters)">重新加载</button>
      </div>
      <div v-else-if="busy" class="discovery-masonry browse-loading" aria-label="正在加载房源">
        <div v-for="n in 8" :key="n" class="discovery-skeleton" aria-hidden="true">
          <div></div>
          <i></i><i></i>
        </div>
      </div>
      <div v-else-if="!result.items.length" class="browse-state">
        <OutlineIcon name="home" :size="40" />
        <h2>没有符合条件的推广帖</h2>
        <p>可以调整地区或租金范围，再找找看。</p>
        <button v-if="activeFilters.length" class="secondary" @click="clearFilters">清除搜索条件</button>
      </div>
      <div v-else class="discovery-masonry feed-grid">
        <PostCard v-for="item in result.items" :key="item.id" :post="item" finding @open="open" />
      </div>
      <PaginationBar
        v-if="!busy && !error"
        :page="result.page"
        :size="result.size"
        :total="result.total"
        @change="load"
      />
    </div>
    <button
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
