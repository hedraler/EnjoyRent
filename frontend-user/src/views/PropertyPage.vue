<script setup lang="ts">
import '../unit-detail.css'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import ReportButton from '../components/ReportButton.vue'
import { useRoute, useRouter } from 'vue-router'
import { contactLocation } from '../chat-workspace'
import { request, user } from '../api'
import { observeFavorites } from '../favorites'
import { type PropertySocial } from '../property-post'
import { rememberView, viewerScope } from '../browsing'
import { retryClick, unconfirmedClick } from '../promotion-clicks'
import { positiveId } from '../business-notices'
import { money, type Property, type PublicUnit } from '../types'
import { facilityLabels, unitPath } from '../unit-details'
import { attributeLabels } from '../../../frontend-shared/rental-attributes'
import OutlineIcon from '../components/OutlineIcon.vue'
import PropertyGallery from '../components/PropertyGallery.vue'
import ThemeSwitch from '../components/ThemeSwitch.vue'
import UnitLandlord from '../components/UnitLandlord.vue'
import PropertyCoupons from '../components/PropertyCoupons.vue'
import UnitRelatedPosts from '../components/UnitRelatedPosts.vue'

const route = useRoute(), router = useRouter()
const fromAssistant = window.history.state?.back === '/agent'
const previous = window.history.state?.back
const findLink = typeof previous === 'string' && previous.startsWith('/find?') ? previous : '/find'
const propertyId = positiveId(route.params.id)
const unitId = positiveId(route.query.unitId)
const click = computed(() => unconfirmedClick(unitId))
const detail = ref<PublicUnit | null>(null)
const error = ref(''), busy = ref(true)
const status = ref<Record<number, string>>({}), statusBusy = ref(true), statusError = ref(false)
const contactBusy = ref(false), contactError = ref('')
const failedCovers = ref(new Set<number>())
const showCoupons = ref(false), showRelated = ref(false)
const lifetime = new AbortController()
const room = computed(() => detail.value?.rentalMode === 'ROOM')
const details = computed(() => detail.value?.unit.details)
const declarations = computed(() => attributeLabels(details.value?.attributes))
const facilities = computed(() => {
  const d = details.value
  return [
    { icon: 'toilet', name: '卫生间', value: d?.toilet && facilityLabels[d.toilet] },
    { icon: 'shower', name: '浴室', value: d?.shower && facilityLabels[d.shower] },
    { icon: 'wifi', name: 'Wi-Fi', value: d?.wifi == null ? null : d.wifi ? '已接入' : '未接入' },
    { icon: 'washer', name: '洗衣机', value: d?.washer && facilityLabels[d.washer] },
  ]
})
let active = true
const starred = ref<boolean>()
const updating = ref(false), starError = ref('')
const notify = observeFavorites((kind,id) => {
  if (kind === 'properties' && id === propertyId) void readFavorite()
})
async function readFavorite() {
  if (!user.value || !active) return
  starError.value = ''
  try {
    const social = await request<PropertySocial>('/api/properties/' + propertyId + '/social', { signal:lifetime.signal })
    if (active) starred.value = social.favorited
  } catch (e) { if (active) starError.value = (e as Error).message }
}
async function favorite() {
  if (!user.value) return router.push({ path: '/login', query: { redirect: route.fullPath } })
  if (updating.value) return
  if (starred.value === undefined) return readFavorite()
  updating.value = true
  starError.value = ''
  try {
    const state = starred.value
    await request('/api/properties/' + propertyId + '/favorite', { method: state ? 'DELETE' : 'PUT' })
    if (active) {
      starred.value = !state
      notify('properties',propertyId)
    }
  } catch (e) { if (active) starError.value = (e as Error).message }
  finally { updating.value = false }
}
onBeforeUnmount(() => {
  active = false
  lifetime.abort()
})

function statusName(id: number) {
  if (statusBusy.value) return '查询中'
  if (status.value[id] === 'AVAILABLE') return '可预约'
  if (status.value[id] === 'RENTED') return '已出租'
  return '状态待确认'
}
async function loadStatus() {
  statusBusy.value = true
  statusError.value = false
  try {
    const rows = await request<{ unitId: number; status: string }[]>(`/api/properties/${propertyId}/availability`, { signal: lifetime.signal }, false)
    status.value = Object.fromEntries(rows.map(row => [row.unitId, row.status]))
    statusError.value = !status.value[unitId]
  } catch {
    status.value = {}
    statusError.value = true
  } finally { statusBusy.value = false }
}
async function load() {
  const account = viewerScope()
  busy.value = true
  error.value = ''
  try {
    if (!propertyId) throw new Error('房源编号无效')
    const base = `/api/properties/${propertyId}`
    if (route.query.unitId === undefined) {
      const legacy = await request<Property>(base, { signal: lifetime.signal }, false)
      const first = legacy.units[0]?.id
      if (!first) throw new Error('房源暂无公开出租单元')
      if (active) await router.replace(unitPath(propertyId, first))
      return
    }
    if (!unitId) throw new Error('出租单元编号无效')
    const item = await request<PublicUnit>(`${base}/units/${unitId}`, { signal: lifetime.signal }, false)
    if (!active) return
    detail.value = item
    // 首屏优先读取出租状态和房东名片。浏览历史本地立即更新，等状态完成后再同步。
    // 状态→查券和名片→关联帖各占一条读取通道。历史单独写入，不阻塞这两条读取。
    const availability = loadStatus()
    void rememberView('properties', propertyId, account, availability)
    void availability.then(() => {
      if (active) showCoupons.value = true
    })
  } catch (e) {
    error.value = (e as Error).message
  } finally { busy.value = false }
}
async function contact() {
  if (!user.value) {
    await router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  contactBusy.value = true
  contactError.value = ''
  try {
    const location = await contactLocation('PERSONAL', 'PROPERTY', propertyId)
    if (active) await router.push(location)
  } catch (e) {
    contactError.value = (e as Error).message
  } finally { contactBusy.value = false }
}
onMounted(() => {
  window.scrollTo({ top: 0, behavior: 'instant' })
  void load()
})
</script>

<template>
  <div class="unit-page">
    <header class="unit-mast">
      <nav aria-label="面包屑">
        <RouterLink class="unit-brand" to="/" aria-label="享租客首页"><OutlineIcon name="home" :size="32" />享租客</RouterLink>
        <button v-if="fromAssistant" type="button" class="text-button" @click="router.back()">返回 AI 找房</button>
        <RouterLink v-else :to="findLink">找房</RouterLink>
        <OutlineIcon name="next" :size="14" />
        <span aria-current="page">{{ detail ? (room ? '房间详情' : '整租详情') : '出租单元详情' }}</span>
      </nav>
      <ThemeSwitch />
    </header>
    <p v-if="busy" class="empty-state" role="status">正在读取出租单元…</p>
    <section v-else-if="error" class="empty-state">
      <h1>出租单元暂不可查看</h1><p role="alert">{{ error }}</p>
      <button class="secondary" @click="load">重试</button>
    </section>
    <template v-else-if="detail">
      <div class="unit-hero">
        <PropertyGallery :ids="details?.photoFileIds ?? []" :title="detail.unit.name" :label="room ? '房间照片' : '整套照片'" />
        <article class="unit-offer">
          <div class="unit-kinds">
            <span class="unit-mode">{{ room ? '分间出租' : '整套出租' }}</span>
            <span class="unit-status" :class="{ available: status[unitId] === 'AVAILABLE' }" role="status">{{ statusName(unitId) }}</span>
            <button type="button" class="unit-star" :disabled="updating" :aria-pressed="!!starred" @click="favorite">
              <OutlineIcon name="star" :size="18" />{{ starred ? '已收藏' : starred === undefined && user ? '查询收藏' : '收藏' }}
            </button>
            <ReportButton subject="PROPERTY" :id="propertyId" :unit-id="unitId"
              :summary="[detail.community, detail.unit.name].filter(Boolean).join(' · ')" />
          </div>
          <p v-if="starError" class="unit-warning" role="alert">{{ starError }}</p>
          <h1>{{ detail.unit.name }}</h1>
          <p class="unit-address"><OutlineIcon name="pin" :size="19" />{{ detail.city }}{{ detail.district }}<span v-if="detail.community">{{ detail.community }}</span></p>
          <p class="unit-price" :aria-label="room ? '本间月租' : '整套月租'"><span>¥</span><strong>{{ money(detail.unit.monthlyRentFen) }}</strong><small>/ 月</small></p>
          <dl class="unit-facts">
            <div><dt>{{ room ? '房间面积' : '房屋面积' }}</dt><dd><b>{{ detail.unit.area }}</b> m²</dd></div>
            <div><dt>朝向</dt><dd>{{ details?.orientation || '待补充' }}</dd></div>
          </dl>
          <UnitLandlord :property-id="propertyId" @settled="showRelated = true" @favorite="starred = $event">
            <button class="unit-ask" :disabled="contactBusy" @click="contact"><OutlineIcon name="message" :size="20" />{{ contactBusy ? '联系中…' : '咨询房东' }}</button>
          </UnitLandlord>
          <div class="unit-actions">
            <button v-if="status[unitId] === 'AVAILABLE' && click" class="unit-book" disabled>
              {{ click.pending ? '正在确认预约来源…' : '待确认预约来源' }}
            </button>
            <RouterLink v-else-if="status[unitId] === 'AVAILABLE'" class="unit-book" :to="{ path: '/orders', query: { kind: 'bookings', new: '1', propertyId, unitId } }">
              <OutlineIcon name="calendar" :size="17" />{{ room ? '预约这间房' : '预约整套看房' }}
            </RouterLink>
            <button v-else class="unit-book" disabled><OutlineIcon name="calendar" :size="17" />{{ status[unitId] === 'RENTED' ? '已出租，暂不可预约' : '暂不可预约' }}</button>
          </div>
          <p v-if="click && !click.pending" class="unit-warning" role="alert">
            详情可正常查看，预约前需要确认推广来源。
            <button type="button" class="text-button" @click="retryClick(unitId)">重新确认来源</button>
          </p>
          <p class="unit-fee">房东接受后支付 50 元预约款，到场不租可全额退还。</p>
          <p v-if="statusError" class="unit-warning" role="alert">暂时无法确认出租状态。<button class="text-button" @click="loadStatus">重新读取出租状态</button></p>
          <p v-if="contactError" class="unit-warning" role="alert">{{ contactError }}</p>
        </article>
      </div>
      <PropertyCoupons v-if="showCoupons" :property-id="propertyId" />
      <div class="unit-spec">
        <section>
          <h2>{{ room ? '房间设施' : '屋内设施' }}</h2>
          <dl class="unit-facilities">
            <div v-for="f in facilities" :key="f.icon"><dt><OutlineIcon :name="f.icon" :size="21" />{{ f.name }}</dt><dd>{{ f.value || '待补充' }}</dd></div>
          </dl>
          <div v-if="declarations.length" class="unit-declarations">
            <h3>房东补充资料</h3>
            <p>{{ declarations.join(' · ') }}</p>
            <small>采光、环境和出行便利程度由房东描述，建议看房时实地确认。</small>
          </div>
        </section>
        <section class="unit-description">
          <h2>{{ room ? '房间介绍' : '房屋介绍' }}</h2>
          <p>{{ details?.description || '介绍待补充' }}</p>
          <span><OutlineIcon name="shield" :size="16" />房东直租 · 资料已审核</span>
        </section>
      </div>
      <section v-if="room && detail.otherRooms.length" class="unit-siblings" aria-labelledby="sibling-heading">
        <header><h2 id="sibling-heading">同一房源的其他房间</h2></header>
        <div class="unit-sibling-list">
          <RouterLink v-for="other in detail.otherRooms" :key="other.id" :to="unitPath(propertyId, other.id)"
            class="unit-sibling" :aria-label="`查看详情：${other.name}`">
            <img v-if="other.coverFileId && !failedCovers.has(other.id)" :src="`/api/files/${other.coverFileId}/content`" alt="" @error="failedCovers.add(other.id)" />
            <span v-else class="unit-thumb-empty" aria-hidden="true"></span>
            <div class="unit-sibling-name"><strong>{{ other.name }}</strong><small>{{ other.area }} m² <i></i> {{ statusName(other.id) }}</small></div>
            <span class="unit-sibling-price">¥ <b>{{ money(other.monthlyRentFen) }}</b> / 月</span>
            <span class="unit-sibling-open">查看详情<OutlineIcon name="next" :size="13" /></span>
          </RouterLink>
        </div>
      </section>
      <UnitRelatedPosts v-if="showRelated" :property-id="detail.propertyId" :unit-id="detail.unit.id" />
    </template>
  </div>
</template>
