<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { request, user } from '../api'
import type { Page } from '../types'
import type { ManagedCooperation, UnitEntry } from '../creator-management'
import {
  budgetOptions,
  emptyDiscoveryFilters,
  restoreDiscovery,
  type DiscoveryProperty,
  type DiscoveryRegion,
} from '../creator-discovery'
import CreatorDiscoveryCard from '../components/CreatorDiscoveryCard.vue'
import CreatorCooperationApply from '../components/CreatorCooperationApply.vue'
import CreatorCooperationDetail from '../components/CreatorCooperationDetail.vue'
import CreatorPager from '../components/CreatorPager.vue'
import OutlineIcon from '../components/OutlineIcon.vue'

const route = useRoute(),
  storageKey = `enjoy-rent.creator-discovery.${user.value?.id}`
const saved = restoreDiscovery(storageKey),
  filters = reactive(saved.filters)
const data = ref<Page<DiscoveryProperty> | null>(null),
  loading = ref(false),
  error = ref(''),
  page = ref(saved.page)
const regions = ref<DiscoveryRegion[]>([]),
  regionError = ref(''),
  regionsLoading = ref(false)
const selectedId = ref<number | null>(null),
  initialUnitId = ref<number | undefined>(),
  strictUnit = ref(false),
  applying = ref(false)
const current = ref<ManagedCooperation | null>(null),
  entryLoading = ref(false),
  entryError = ref(''),
  askIncludePast = ref(false)
const notice = ref(''),
  submittedUnits = new Set<number>()
const cities = computed(() => [...new Set(regions.value.map((region) => region.city))].filter(Boolean))
const districts = computed(() =>
  [
    ...new Set(
      regions.value
        .filter((region) => !filters.city || region.city === filters.city)
        .map((region) => region.district),
    ),
  ].filter(Boolean),
)
const query = computed(() => {
  const params = new URLSearchParams({
    city: filters.city,
    district: filters.district,
    mode: filters.mode,
    includePast: String(filters.includePast),
    sort: filters.sort,
  })
  const [min, max] = filters.budget.split('-')
  if (min) params.set('minRentFen', min)
  if (max) params.set('maxRentFen', max)
  return params.toString()
})
let sequence = 0,
  entrySequence = 0,
  regionSequence = 0,
  alive = true,
  first = true,
  main: HTMLElement | null = null
function persist() {
  try {
    sessionStorage.setItem(
      storageKey,
      JSON.stringify({ filters, page: page.value, scroll: main?.scrollTop || 0 }),
    )
  } catch {
    /* 存储不可用仍可正常浏览。 */
  }
}
async function load(nextPage = page.value, restoreScroll = false) {
  const run = ++sequence
  loading.value = true
  error.value = ''
  try {
    const result = await request<Page<DiscoveryProperty>>(
      `/api/creator/discovery/properties?${query.value}&page=${nextPage}&size=6`,
    )
    if (!alive || run !== sequence) return
    const last = Math.max(1, Math.ceil(result.total / result.size))
    if (nextPage > last) {
      await load(last)
      return
    }
    // 已成功提交的对象立即从本页剔除，失败的刷新不会恢复过期卡片。
    result.items = result.items
      .map((item) => ({ ...item, units: item.units.filter((unit) => !submittedUnits.has(unit.unitId)) }))
      .filter((item) => item.units.length)
    data.value = result
    page.value = nextPage
    await nextTick()
    if (restoreScroll && main) main.scrollTop = saved.scroll
    persist()
  } catch (e) {
    if (alive && run === sequence) error.value = (e as Error).message
  } finally {
    if (alive && run === sequence) loading.value = false
  }
}
async function loadRegions() {
  const run = ++regionSequence
  regionsLoading.value = true
  regionError.value = ''
  try {
    const values = await request<DiscoveryRegion[]>(
      `/api/creator/discovery/regions?includePast=${filters.includePast}`,
    )
    if (alive && run === regionSequence) regions.value = values
  } catch (e) {
    if (alive && run === regionSequence) regionError.value = (e as Error).message
  } finally {
    if (alive && run === regionSequence) regionsLoading.value = false
  }
}
watch(
  query,
  () => {
    const initial = first
    first = false
    if (!initial) {
      page.value = 1
      data.value = null
      if (main) main.scrollTop = 0
    }
    void load(initial ? saved.page : 1, initial)
  },
  { immediate: true },
)
watch(() => filters.includePast, loadRegions)
function reset() {
  Object.assign(filters, emptyDiscoveryFilters())
}
function apply(property: DiscoveryProperty) {
  // 用户已主动选择卡片，忽略更早的链接核对结果。
  entrySequence++
  entryLoading.value = false
  entryError.value = ''
  askIncludePast.value = false
  strictUnit.value = false
  selectedId.value = property.propertyId
  initialUnitId.value = property.units[0]?.unitId
  applying.value = true
}
async function resolveEntry() {
  const run = ++entrySequence
  entryError.value = ''
  askIncludePast.value = false
  const value = route.query.unitId
  const id = Number(value)
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value) || !Number.isSafeInteger(id)) {
    entryError.value = '出租对象链接无效，请重新选择房源'
    return
  }
  entryLoading.value = true
  try {
    const entry = await request<UnitEntry>(`/api/creator/units/${id}/entry`)
    if (!alive || run !== entrySequence) return
    if (entry.unitId !== id || (entry.current && entry.current.cooperation.unitId !== id))
      throw new Error('出租对象信息已变化，请重新核对')
    if (entry.current) {
      current.value = entry.current
      return
    }
    if (!entry.propertyId) throw new Error('此房源暂不可申请')
    if (entry.previouslyCooperated && !filters.includePast) {
      askIncludePast.value = true
      return
    }
    strictUnit.value = true
    selectedId.value = entry.propertyId
    initialUnitId.value = id
    applying.value = true
  } catch (e) {
    if (alive && run === entrySequence) entryError.value = (e as Error).message
  } finally {
    if (alive && run === entrySequence) entryLoading.value = false
  }
}
function continuePast() {
  filters.includePast = true
  void resolveEntry()
}
function revoked() {
  current.value = null
  notice.value = '合作已撤销，历史内容与收益记录保留'
  void load()
  void loadRegions()
}
function submitted(unitId: number) {
  submittedUnits.add(unitId)
  if (data.value)
    data.value.items = data.value.items
      .map((item) => ({ ...item, units: item.units.filter((unit) => unit.unitId !== unitId) }))
      .filter((item) => item.units.length)
  notice.value = '报价已提交，等待房东确认'
  void load()
  void loadRegions()
}
function changePage(value: number) {
  if (main) main.scrollTop = 0
  void load(value)
}
onMounted(() => {
  main = document.querySelector('.cw-main')
  if (main) {
    main.scrollTop = saved.scroll
    main.addEventListener('scroll', persist, { passive: true })
  }
  void loadRegions()
  if (route.query.unitId !== undefined) void resolveEntry()
})
onBeforeUnmount(() => {
  persist()
  alive = false
  sequence++
  regionSequence++
  main?.removeEventListener('scroll', persist)
})
</script>
<template>
  <section class="cm-page cd-page" aria-label="寻找合作">
    <header class="cw-page-heading">
      <div>
        <h1>寻找合作</h1>
        <p>找到适合你分享的房源，开启下一次合作。</p>
      </div>
      <div class="cd-heading-aside">
        <RouterLink to="/creator/cooperations" class="cm-text-link"
          >查看合作房源<OutlineIcon name="arrow" :size="16" /></RouterLink
        ><small>房东确认授权后，即可发布推广帖</small>
      </div>
    </header>
    <p v-if="notice" class="cm-notice" role="status">
      {{ notice }}
      <RouterLink v-if="submittedUnits.size" to="/creator/cooperations?status=PENDING" class="cm-text-link">查看进度</RouterLink>
    </p>
    <p v-if="entryLoading" class="cm-notice" role="status">正在核对原出租对象与合作状态…</p>
    <p v-else-if="entryError" class="cw-error" role="alert">
      {{ entryError }}<button @click="resolveEntry">重新核对链接</button>
    </p>
    <p v-else-if="askIncludePast" class="cm-notice" role="status">
      你曾推广过这个出租对象，当前筛选不包含历史合作。
      <button class="cm-text-link" @click="continuePast">包含曾合作房源并继续</button>
    </p>
    <div class="cd-filters" role="group" aria-label="筛选房源">
      <label class="cd-filter"
        ><span>城市</span
        ><select v-model="filters.city" :disabled="regionsLoading" @change="filters.district = ''">
          <option value="">全部城市</option>
          <option v-if="filters.city && !cities.includes(filters.city)" :value="filters.city">
            {{ filters.city }}
          </option>
          <option v-for="city in cities" :key="city" :value="city">{{ city }}</option>
        </select></label
      >
      <label class="cd-filter"
        ><span>区域</span
        ><select v-model="filters.district" :disabled="regionsLoading">
          <option value="">全部区域</option>
          <option v-if="filters.district && !districts.includes(filters.district)" :value="filters.district">
            {{ filters.district }}
          </option>
          <option v-for="district in districts" :key="district" :value="district">{{ district }}</option>
        </select></label
      >
      <label class="cd-filter"
        ><span>出租方式</span
        ><select v-model="filters.mode">
          <option value="">全部方式</option>
          <option value="WHOLE">整套出租</option>
          <option value="ROOM">分间出租</option>
        </select></label
      >
      <label class="cd-filter cd-budget"
        ><span>月租范围</span
        ><select v-model="filters.budget">
          <option v-for="option in budgetOptions" :key="option.value" :value="option.value">
            {{ option.label }}
          </option>
        </select></label
      >
      <button type="button" class="cd-reset" @click="reset">重置</button>
    </div>
    <p v-if="regionError" class="cw-error" role="alert">
      地区选项读取失败：{{ regionError }}<button @click="loadRegions">重试地区</button>
    </p>
    <div class="cd-results-bar">
      <div class="cd-results-caption">
        <span v-if="data"
          >为你找到 <strong>{{ data.total }}</strong> 处可合作房源</span
        ><span v-else>{{ loading ? '正在寻找合适房源…' : '寻找可合作房源' }}</span
        ><small>优先匹配所选区域与预算</small>
      </div>
      <div class="cd-results-controls">
        <label class="cd-history"
          ><input v-model="filters.includePast" type="checkbox" />包含曾合作房源</label
        >
        <div class="cd-sorts" aria-label="房源排序">
          <button
            v-for="sort in [
              { value: 'recommended', label: '推荐排序' },
              { value: 'updated', label: '最近更新' },
              { value: 'rent', label: '租金从低到高' },
            ]"
            :key="sort.value"
            :class="{ active: filters.sort === sort.value }"
            :aria-pressed="filters.sort === sort.value"
            @click="filters.sort = sort.value"
          >
            {{ sort.label }}
          </button>
        </div>
      </div>
    </div>
    <p v-if="error" class="cw-error" role="alert">{{ error }}<button @click="load()">重新加载房源</button></p>
    <section class="cd-grid" aria-label="可申请的房源" :aria-busy="loading">
      <CreatorDiscoveryCard
        v-for="property in data?.items"
        :key="property.propertyId"
        :property="property"
        :matched-region="!!(filters.city || filters.district)"
        :matched-budget="!!filters.budget"
        @apply="apply"
      />
    </section>
    <div v-if="!data?.items.length" class="cd-empty">
      <OutlineIcon name="search" :size="36" />
      <h2>{{ loading ? '正在读取房源…' : error ? '房源暂不可用' : '暂时没有符合条件的房源' }}</h2>
      <template v-if="!loading && !error"
        ><p>试试其他区域、出租方式或租金范围，寻找更多合作。</p>
        <button class="cm-button" @click="reset">重置筛选</button></template
      >
    </div>
    <CreatorPager v-if="data" v-bind="data" :busy="loading" @change="changePage" />
    <div class="cd-guidance">
      <span
        ><OutlineIcon
          name="shield"
          :size="15"
        />仅展示你当前可申请的房源，已授权及待确认的出租对象不会重复推荐。</span
      ><span>选房源 → 提出报价 → 房东确认</span>
    </div>
    <CreatorCooperationDetail v-if="current" :selected="current" @close="current = null" @revoked="revoked" />
    <CreatorCooperationApply
      :open="applying"
      :property-id="selectedId"
      :initial-unit-id="initialUnitId"
      :strict-unit="strictUnit"
      :include-past="filters.includePast"
      @close="applying = false"
      @submitted="submitted"
    />
  </section>
</template>
