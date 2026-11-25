<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { request, post, user } from '../api'
import { money, type Property } from '../types'
import PropertyGallery from '../components/PropertyGallery.vue'
import { rememberView, viewerScope } from '../browsing'

const route = useRoute(),
  router = useRouter()
const property = ref<Property | null>(null),
  error = ref(''),
  busy = ref(true)
const availability = ref<Record<number, string>>({}),
  availabilityBusy = ref(true),
  availabilityError = ref('')
const contactBusy = ref(false),
  contactError = ref('')
const availableUnits = computed(
  () => property.value?.units.filter((unit) => unit.id && availability.value[unit.id] === 'AVAILABLE') ?? [],
)
const prices = computed(() => availableUnits.value.map((unit) => unit.monthlyRentFen))
const lowestRent = computed(() => (prices.value.length ? Math.min(...prices.value) : null))
const hasRentRange = computed(() => lowestRent.value !== null && Math.max(...prices.value) > lowestRent.value)
const wholeUnit = computed(() =>
  property.value?.rentalMode === 'WHOLE' ? property.value.units[0] : undefined,
)

async function contact() {
  contactBusy.value = true
  contactError.value = ''
  try {
    if (!user.value) {
      await router.push(`/login?redirect=/homes/${route.params.id}`)
      return
    }
    await post('/api/conversations', { contextType: 'PROPERTY', contextId: Number(route.params.id) })
    await router.push('/messages')
  } catch (e) {
    contactError.value = (e as Error).message
  } finally {
    contactBusy.value = false
  }
}
async function loadAvailability() {
  availabilityBusy.value = true
  availabilityError.value = ''
  try {
    const units = await request<{ unitId: number; status: string }[]>(
      `/api/properties/${route.params.id}/availability`,
      {},
      false,
    )
    availability.value = Object.fromEntries(units.map((unit) => [unit.unitId, unit.status]))
  } catch {
    availability.value = {}
    availabilityError.value = '暂时无法确认出租状态，请重新读取后再预约。'
  } finally {
    availabilityBusy.value = false
  }
}
async function load() {
  const account = viewerScope()
  busy.value = true
  error.value = ''
  try {
    property.value = await request<Property>(`/api/properties/${route.params.id}`, {}, false)
    void rememberView('properties', property.value.id, account)
    busy.value = false
    await loadAvailability()
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
onMounted(load)
</script>
<template>
  <section class="container page property-detail">
    <RouterLink to="/" class="back-link">返回房源列表</RouterLink>
    <p v-if="busy" class="empty-state" role="status">正在读取房源…</p>
    <div v-else-if="error" class="empty-state">
      <h2>房源暂不可查看</h2>
      <p role="alert">{{ error }}</p>
      <button class="secondary" @click="load">重试</button>
    </div>
    <template v-else-if="property">
      <header class="property-heading">
        <span class="badge approved">{{ property.rentalMode === 'WHOLE' ? '整套出租' : '分间出租' }}</span
        ><span class="hint">房东直租 · 资料已审核</span>
        <h1>{{ property.title }}</h1>
        <p>{{ property.city }} · {{ property.district }} · {{ property.community }}</p>
      </header>
      <div class="property-layout">
        <div class="property-content">
          <PropertyGallery :ids="property.photoFileIds" :title="property.title" />
          <p class="gallery-caption">看房前，请与房东确认所选房间及对应照片。</p>
          <section id="rental-units" class="panel property-units">
            <h2>{{ property.rentalMode === 'WHOLE' ? '整套出租信息' : '房间与租金' }}</h2>
            <p class="section-caption">
              {{
                property.rentalMode === 'WHOLE'
                  ? '核对面积和月租，再选择预约看房。'
                  : '每个房间独立报价，请选择你想预约的房间。'
              }}
            </p>
            <table class="data-table">
              <thead>
                <tr>
                  <th>{{ property.rentalMode === 'WHOLE' ? '房屋' : '房间' }}</th>
                  <th>面积</th>
                  <th>月租</th>
                  <th>出租状态</th>
                  <th>操作</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="unit in property.units" :key="unit.id">
                  <td>
                    <strong>{{ unit.name }}</strong>
                    <div class="unit-reference">出租编号 #{{ unit.id }}</div>
                  </td>
                  <td>{{ unit.area }} ㎡</td>
                  <td class="unit-rent">¥{{ money(unit.monthlyRentFen) }}<small> / 月</small></td>
                  <td>
                    <span v-if="availabilityBusy" class="hint">查询中</span
                    ><span v-else-if="availability[unit.id ?? 0] === 'RENTED'" class="badge">已出租</span
                    ><span v-else-if="availability[unit.id ?? 0] === 'AVAILABLE'" class="badge approved"
                      >可预约</span
                    ><span v-else class="hint">待确认</span>
                  </td>
                  <td>
                    <RouterLink
                      v-if="unit.id && availability[unit.id] === 'AVAILABLE'"
                      :to="`/bookings?unitId=${unit.id}`"
                      class="button small"
                      >预约看房</RouterLink
                    ><span v-else class="hint">{{ availabilityBusy ? '正在查询' : '暂不可预约' }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
            <p v-if="availabilityError" class="alert" role="alert">
              {{ availabilityError }}
              <button class="text-button" :disabled="availabilityBusy" @click="loadAvailability">
                重新读取出租状态
              </button>
            </p>
          </section>
          <article class="panel">
            <h2>关于这个家</h2>
            <p class="description">{{ property.description }}</p>
            <p class="quiet-note">
              详细门牌和产权材料仅向有权限的用户展示。资料审核用于材料核验，请以实地查看和实际签约信息为准。
            </p>
          </article>
        </div>
        <aside class="property-summary" aria-label="租金与联系房东">
          <span class="muted">{{ property.rentalMode === 'WHOLE' ? '整套月租' : '房间月租' }}</span>
          <p v-if="lowestRent !== null" class="summary-rent">
            ¥<strong>{{ money(lowestRent) }}</strong
            ><small>{{ hasRentRange ? '起 / 月' : '/ 月' }}</small>
          </p>
          <p v-else class="summary-rent">{{ availabilityBusy ? '正在确认出租状态…' : '当前暂不可预约' }}</p>
          <dl class="summary-facts">
            <div>
              <dt>所在区域</dt>
              <dd>{{ property.city }} {{ property.district }}</dd>
            </div>
            <div>
              <dt>小区</dt>
              <dd>{{ property.community }}</dd>
            </div>
            <div>
              <dt>出租方式</dt>
              <dd>{{ property.rentalMode === 'WHOLE' ? '整套出租' : '分间出租' }}</dd>
            </div>
            <div v-if="wholeUnit">
              <dt>房屋面积</dt>
              <dd>{{ wholeUnit.area }} ㎡</dd>
            </div>
            <div v-else>
              <dt>房间数量</dt>
              <dd>{{ property.units.length }} 间</dd>
            </div>
          </dl>
          <a
            v-if="property.rentalMode === 'ROOM' && availableUnits.length"
            href="#rental-units"
            class="button"
            >选择房间并预约</a
          >
          <RouterLink
            v-else-if="wholeUnit?.id && availability[wholeUnit.id] === 'AVAILABLE'"
            :to="`/bookings?unitId=${wholeUnit.id}`"
            class="button"
            >预约整套看房</RouterLink
          >
          <button v-else disabled>{{ availabilityBusy ? '正在确认出租状态' : '当前暂不可预约' }}</button>
          <button class="secondary" :disabled="contactBusy" @click="contact">
            {{ contactBusy ? '正在发起咨询…' : '留言咨询房东' }}
          </button>
          <p v-if="contactError" class="error" role="alert">{{ contactError }}</p>
          <p class="quiet-note">房东接受后支付50元预约款；到场不租全退。可在预约页面查看具体进度。</p>
        </aside>
      </div>
    </template>
  </section>
</template>
