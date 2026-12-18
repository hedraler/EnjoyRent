<script setup lang="ts">
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'
import { ApiError, post, request } from '../api'
import { toFen } from '../journey'
import { beijingInput, beijingInstant } from '../business-time'
import { currency, quoteFee } from '../creator-management'
import { rentLabel, type DiscoveryProperty } from '../creator-discovery'
import CreatorDrawer from './CreatorDrawer.vue'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{
  open: boolean
  propertyId: number | null
  initialUnitId?: number
  strictUnit?: boolean
  includePast: boolean
}>()
const emit = defineEmits<{ close: []; submitted: [unitId: number] }>()
const property = ref<DiscoveryProperty | null>(null),
  unitId = ref(0),
  loading = ref(false),
  busy = ref(false)
const error = ref(''),
  stale = ref(false),
  success = ref(false),
  failedPhoto = ref(false)
const arrival = ref('20.00'),
  deal = ref('1000.00'),
  expires = ref(''),
  formId = useId()
let sequence = 0,
  alive = true,
  previousTarget = '',
  requestId = crypto.randomUUID(),
  lastPayload = ''
const estimate = computed(() => {
  try {
    const a = toFen(arrival.value),
      d = toFen(deal.value)
    return { arrival: a, deal: d, arrivalFee: quoteFee(a), dealFee: quoteFee(d) }
  } catch {
    return null
  }
})
const selectedUnit = computed(() => property.value?.units.find((unit) => unit.unitId === unitId.value))
const missingOriginal = '原出租对象目前无法申请，请关闭后重新选择房源，或到合作房源查看已有报价。'
async function loadProperty() {
  if (!props.propertyId) return
  const run = ++sequence
  loading.value = true
  error.value = ''
  property.value = null
  stale.value = false
  failedPhoto.value = false
  try {
    const value = await request<DiscoveryProperty>(
      `/api/creator/discovery/properties/${props.propertyId}?includePast=${props.includePast}`,
    )
    if (!alive || run !== sequence) return
    if (value.propertyId !== props.propertyId) throw new Error('房源信息已变化，请重新核对')
    // 旧链接始终指向原单元，不能拿同套住房的其他房间替代它。
    if (props.strictUnit) {
      const original = value.units.find((unit) => unit.unitId === props.initialUnitId)
      if (!original) {
        unitId.value = 0
        error.value = missingOriginal
        return
      }
      property.value = { ...value, units: [original] }
      unitId.value = original.unitId
      return
    }
    property.value = value
    const preferred = unitId.value || props.initialUnitId
    unitId.value =
      value.units.find((unit) => unit.unitId === preferred)?.unitId ?? value.units[0]?.unitId ?? 0
  } catch (e) {
    if (alive && run === sequence)
      error.value =
        e instanceof ApiError && e.status === 404
          ? props.strictUnit ? missingOriginal : '此房源暂无可申请对象，可能已出租、下架或已提交合作。请返回刷新房源。'
          : (e as Error).message
  } finally {
    if (alive && run === sequence) loading.value = false
  }
}
watch(
  () => [props.open, props.propertyId, props.initialUnitId, props.strictUnit] as const,
  ([open, id, initial, strict]) => {
    if (!open) {
      sequence++
      return
    }
    success.value = false
    const target = String(id) + ':' + (strict ? initial : 'choose')
    if (target !== previousTarget) {
      previousTarget = target
      unitId.value = props.initialUnitId ?? 0
      arrival.value = '20.00'
      deal.value = '1000.00'
      expires.value = beijingInput(Date.now() + 30 * 86400000)
      requestId = crypto.randomUUID()
      lastPayload = ''
    }
    void loadProperty()
  },
  { immediate: true },
)

async function offer() {
  if (busy.value || loading.value || !selectedUnit.value || stale.value) return
  if (props.strictUnit && unitId.value !== props.initialUnitId) return
  error.value = ''
  try {
    const a = toFen(arrival.value),
      d = toFen(deal.value),
      expiresAt = beijingInstant(expires.value),
      expiry = Date.parse(expiresAt)
    if (!a && !d) throw new Error('到场与成交奖励不能同时为零')
    if (expiry <= Date.now() || expiry > Date.now() + 366 * 86400000)
      throw new Error('授权到期时间须在未来一年内')
    const values = {
      unitId: unitId.value,
      arrivalFen: a,
      dealFen: d,
      expiresAt,
    }
    const payload = JSON.stringify(values)
    if (lastPayload && payload !== lastPayload) requestId = crypto.randomUUID()
    lastPayload = payload
    busy.value = true
    await post('/api/cooperations', { ...values, requestId })
    if (!alive) return
    success.value = true
    emit('submitted', unitId.value)
    requestId = crypto.randomUUID()
    lastPayload = ''
  } catch (e) {
    if (!alive) return
    error.value = (e as Error).message
    if (e instanceof ApiError && [403, 404, 409].includes(e.status)) stale.value = true
  } finally {
    busy.value = false
  }
}
onBeforeUnmount(() => {
  alive = false
  sequence++
})
</script>
<template>
  <CreatorDrawer
    :open="open"
    :title="success ? '申请已提交' : '申请合作'"
    class="cd-apply-drawer"
    :subtitle="success ? '房东确认后，即可发布推广帖。' : '选择出租对象，向房东提出你的合作报价。'"
    :busy="busy"
    @close="emit('close')"
  >
    <div v-if="success" class="cd-success" role="status">
      <OutlineIcon name="shield" :size="48" />
      <h3>等待 {{ property?.ownerName }} 确认</h3>
      <p>{{ property?.title }} · {{ selectedUnit?.name }}</p>
      <p>可在「合作房源 → 待房东确认」查看报价与进度。</p>
      <RouterLink class="cm-button primary" to="/creator/cooperations?status=PENDING"
        >查看合作房源<OutlineIcon name="arrow" :size="16"
      /></RouterLink>
    </div>
    <template v-else>
      <p v-if="loading" class="cm-empty" role="status">正在核对可申请的出租对象…</p>
      <form v-if="property" :id="formId" @submit.prevent="offer">
        <fieldset :disabled="busy || stale" class="cm-fieldset">
          <div class="cd-drawer-section">
            合作房源<button type="button" class="cm-text-link" @click="emit('close')">重新选择</button>
          </div>
          <div class="cd-selected-property">
            <div class="cd-selected-photo">
              <img
                v-if="property.photoFileIds[0] && !failedPhoto"
                :src="`/api/files/${property.photoFileIds[0]}/content`"
                :alt="property.title"
                @error="failedPhoto = true"
              /><OutlineIcon v-else name="building" :size="28" />
            </div>
            <div>
              <h3>{{ property.title }}</h3>
              <p>
                {{
                  [property.city, property.district, property.rentalMode === 'ROOM' ? '分间出租' : '整套出租']
                    .filter(Boolean)
                    .join(' · ')
                }}
              </p>
              <p>房东：{{ property.ownerName }}</p>
            </div>
          </div>
          <fieldset class="cm-fieldset cd-unit-fieldset">
            <legend>选择出租对象 <small>每次申请一个对象</small></legend>
            <div class="cd-unit-options">
              <label
                v-for="unit in property.units"
                :key="unit.unitId"
                class="cd-unit-option"
                :class="{ selected: unitId === unit.unitId }"
                ><input
                  v-model="unitId"
                  type="radio"
                  :name="`${formId}-unit`"
                  :value="unit.unitId"
                  required
                /><strong>{{ unit.name }}</strong
                ><span>{{ unit.area }}㎡ · {{ unit.previouslyCooperated ? '曾合作' : '当前可申请' }}</span
                ><b>¥ {{ rentLabel(unit.monthlyRentFen) }}<small>/ 月</small></b></label
              >
            </div>
          </fieldset>
          <h3 class="cd-drawer-section">我的合作报价<small>奖励金额由你提出</small></h3>
          <div class="cm-form-two">
            <div class="cm-field">
              <label :for="`${formId}-arrival`">到场奖励（元）</label
              ><input
                :id="`${formId}-arrival`"
                v-model="arrival"
                inputmode="decimal"
                maxlength="10"
                required
              />
              <p class="cm-tip">完成有效到场后产生奖励</p>
            </div>
            <div class="cm-field">
              <label :for="`${formId}-deal`">独立成交奖励（元）</label
              ><input :id="`${formId}-deal`" v-model="deal" inputmode="decimal" maxlength="10" required />
              <p class="cm-tip">满足独立成交条件后产生奖励</p>
            </div>
          </div>
          <div class="cm-field">
            <label :for="`${formId}-expires`">授权截止时间</label
            ><input
              :id="`${formId}-expires`"
              v-model="expires"
              type="datetime-local"
              required
              :aria-describedby="`${formId}-zone`"
            />
            <p :id="`${formId}-zone`" class="cm-tip">请按北京时间填写。</p>
          </div>
          <div class="cm-estimate">
            <h3>按当前报价，扣费后实得<span>服务费 0.6%</span></h3>
            <template v-if="estimate"
              ><div class="cm-detail-pair">
                <span>到场奖励</span><strong>¥ {{ currency(estimate.arrival - estimate.arrivalFee) }}</strong>
              </div>
              <div class="cm-detail-pair">
                <span>独立成交奖励</span><strong>¥ {{ currency(estimate.deal - estimate.dealFee) }}</strong>
              </div></template
            >
            <p v-else>请填写有效金额，最多两位小数。</p>
            <p>两种奖励独立计算、不相互抵扣。当前为模拟资金，最终以双方确认的合作条款为准。</p>
          </div>
          <div class="cm-drawer-note">
            <h4>房东确认后，才可发布推广帖</h4>
            <p>提交后可在「合作房源 → 待房东确认」查看进度。待确认期间，可撤回申请后重新报价。</p>
          </div>
        </fieldset>
      </form>
      <p v-if="error" class="cw-error" role="alert">
        {{ error
        }}<button v-if="!property || stale" :disabled="loading" @click="loadProperty">重新核对房源</button>
      </p>
    </template>
    <template #footer
      ><template v-if="success"><button class="cm-button" @click="emit('close')">继续寻找</button></template
      ><template v-else
        ><span class="cm-left-note">{{
          property ? `报价将发送给 ${property.ownerName}` : '选择可申请的房源'
        }}</span
        ><button class="cm-button" :disabled="busy" @click="emit('close')">取消</button
        ><button
          type="submit"
          class="cm-button primary"
          :form="formId"
          :disabled="busy || loading || !selectedUnit || !estimate || stale"
        >
          {{ busy ? '提交中…' : '提交合作申请' }}<OutlineIcon name="arrow" :size="16" /></button></template
    ></template>
  </CreatorDrawer>
</template>
