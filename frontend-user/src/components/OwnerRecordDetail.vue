<script setup lang="ts">
import ChatContactButton from "./ChatContactButton.vue"
import { computed, nextTick, onScopeDispose, ref, watch } from 'vue'
import { post, user } from '../api'
import { amount } from '../business-notices'
import { localTime } from '../types'
import {
  homeName,
  ownerApi,
  ownerState,
  useOwnerRead,
  type OwnerOffer,
  type OwnerVisit,
} from '../owner-workspace'
import OutlineIcon from './OutlineIcon.vue'
import OwnerPropertySummary from './OwnerPropertySummary.vue'
import OwnerState from './OwnerState.vue'
const props = defineProps<{ kind: 'visit' | 'offer'; id: number }>()
const emit = defineEmits<{ close: []; busy: [value: boolean]; saved: [message: string]; stale: [] }>()
const offers = useOwnerRead<OwnerOffer>(() =>
  props.kind === 'offer' ? `${ownerApi}/offers/${props.id}` : '',
)
const visits = useOwnerRead<OwnerVisit>(() =>
  props.kind === 'visit' ? `${ownerApi}/visits/${props.id}` : '',
)
const { data: offer } = offers,
  { data: visit } = visits
const record = computed(() => (props.kind === 'offer' ? offers : visits))
const error = computed(() => record.value.error.value)
const quote = computed(() => offer.value?.quote)
const confirming = ref<'' | 'approve' | 'reject' | 'revoke'>(''),
  actionError = ref(''),
  busy = ref(false)
const heading = ref<HTMLElement>(),
  now = ref(Date.now())
const tick = window.setInterval(() => {
  now.value = Date.now()
}, 1000)
const onTime = computed(() => visit.value && Date.parse(visit.value.startsAt) >= now.value + 15 * 60_000)
const validQuote = computed(() => quote.value && Date.parse(quote.value.expiresAt) > now.value)
const labels = { approve: '确认授权', reject: '确认拒绝', revoke: '确认撤销' }
const questions = {
  approve: '确认授予推广权限？',
  reject: '确认拒绝本次申请？',
  revoke: '确认撤销推广授权？',
}
const rows = computed(() =>
  !quote.value
    ? []
    : [
        {
          label: '有效到场',
          gross: quote.value.arrivalFen,
          fee: quote.value.arrivalFeeFen,
          net: quote.value.arrivalNetFen,
        },
        {
          label: '租赁成交',
          gross: quote.value.dealFen,
          fee: quote.value.dealFeeFen,
          net: quote.value.dealNetFen,
        },
      ],
)
const title = computed(() =>
  confirming.value
    ? questions[confirming.value]
    : props.kind === 'offer'
      ? '推广合作申请'
      : visit.value?.status === 'REQUESTED'
        ? '确认看房预约'
        : '看房接待安排',
)
watch(confirming, async () => {
  await nextTick()
  heading.value?.focus({ preventScroll: true })
})
let active = true
onScopeDispose(() => {
  active = false
  window.clearInterval(tick)
})
async function commit() {
  if (busy.value) return
  const decision = confirming.value,
    q = quote.value,
    v = visit.value
  if (props.kind === 'offer' && (!q || !decision || !validQuote.value)) return
  if (props.kind === 'visit' && (!v || v.status !== 'REQUESTED' || !onTime.value)) return
  const actor = user.value?.id
  busy.value = true
  emit('busy', true)
  actionError.value = ''
  try {
    let message: string
    if (q && decision) {
      const revoke = decision === 'revoke'
      const reason = {
        approve: '房东核对两项奖励报价后同意授予推广权限',
        reject: '房东核对创作者报价后拒绝本次推广申请',
        revoke: '房东确认撤销本次合作授权并停止新推广',
      }[decision]
      await post(`/api/cooperations/${q.id}/${revoke ? 'revoke' : 'decision'}`, {
        version: q.version,
        reason,
        ...(revoke ? {} : { approve: decision === 'approve' }),
      })
      message = {
        approve: '已接受报价，推广授权已生效。',
        reject: '已拒绝这份推广申请。',
        revoke: '推广授权已撤销。',
      }[decision]
    } else if (v) {
      await post(`/api/bookings/${v.id}/accept`, {
        version: v.version,
        reason: '房东核对看房时间与接待地址后确认接待',
      })
      message = '已确认接待，等待租客支付预约款。'
    } else return
    if (active && actor === user.value?.id) emit('saved', message)
  } catch (e) {
    if (active && actor === user.value?.id) {
      actionError.value = (e as Error).message
      confirming.value = ''
      record.value.reload()
      emit('stale')
    }
  } finally {
    if (active) {
      busy.value = false
      emit('busy', false)
    }
  }
}
</script>
<template>
  <div class="ow-drawer-body">
    <div class="ow-drawer-ref">
      <span>{{ kind === 'offer' ? '合作申请' : '预约' }} #{{ id }}</span
      ><OwnerState v-if="quote || visit" :status="(quote || visit)!.status" />
    </div>
    <h2 id="ow-drawer-title" ref="heading" tabindex="-1">{{ title }}</h2>
    <p v-if="actionError" class="ow-feedback" role="alert">{{ actionError }}</p>
    <p v-if="error" class="ow-feedback" role="alert">
      {{ error }} <button @click="record.reload()">重新读取详情</button>
    </p>
    <template v-else-if="offer && quote">
      <p class="ow-intro">
        <b>{{ offer.creator }}</b
        >{{ confirming ? ' · ' + homeName(offer.home) : ' 申请推广以下出租对象。' }}
      </p>
      <OwnerPropertySummary :home="offer.home" />
      <template v-if="!confirming">
        <div class="ow-detail-fields">
          <p>
            <span>申请时间</span><b>{{ localTime(offer.createdAt) }}</b>
          </p>
          <p>
            <span>授权截止</span><b>{{ localTime(quote.expiresAt) }}</b>
          </p>
        </div>
        <h3>奖励报价</h3>
        <table class="ow-rewards" aria-label="奖励报价" role="table">
          <thead role="rowgroup">
            <tr role="row">
              <th scope="col" role="columnheader">达成条件</th>
              <th scope="col" role="columnheader">房东承担</th>
              <th scope="col" role="columnheader">平台服务费</th>
              <th scope="col" role="columnheader">创作者实得</th>
            </tr>
          </thead>
          <tbody role="rowgroup">
            <tr v-for="r in rows" :key="r.label" role="row">
              <th scope="row" role="rowheader">{{ r.label }}</th>
              <td role="cell" data-label="房东承担">{{ amount(r.gross) }}</td>
              <td role="cell" data-label="平台服务费">{{ amount(r.fee) }}</td>
              <td role="cell" data-label="创作者实得">{{ amount(r.net) }}</td>
            </tr>
          </tbody>
        </table>
        <div class="ow-quote-total">
          <small>两项均达成时，房东累计承担</small
          ><strong>{{ amount(quote.arrivalFen + quote.dealFen) }}</strong>
        </div>
        <p class="ow-fine-print">
          两项奖励独立结算。房东承担的金额已含 {{ quote.feePerMille / 10 }}%
          平台服务费。接受后，创作者可在授权期内推广该出租对象。
        </p>
        <p v-if="quote.reason && quote.status !== 'PENDING'" class="ow-fine-print">
          处理说明：{{ quote.reason }}
        </p>
      </template>
      <template v-else>
        <p v-if="confirming === 'approve'" class="ow-decision-note">
          授权截止至 {{ localTime(quote.expiresAt) }}。到场奖励 <span>{{ amount(quote.arrivalFen) }}</span>，成交奖励
          <span>{{ amount(quote.dealFen) }}</span>。
        </p>
        <p v-else class="ow-decision-note">
          {{
            confirming === 'reject'
              ? '这份报价将标记为已拒绝，创作者可以查看处理结果。'
              : '撤销后，创作者将无法再使用此授权进行新推广。'
          }}
        </p>
        <p v-if="confirming === 'approve'" class="ow-fine-print">
          确认授权时预算余额保持不变。接受对应推广预约时预留到场奖励，确认成交意向时另行预留成交奖励。
        </p>
      </template>
      <p v-if="['PENDING', 'ACTIVE'].includes(quote.status) && !validQuote" class="ow-feedback">
        报价已到期。<button @click="record.reload()">刷新状态</button>
      </p>
    </template>
    <template v-else-if="visit">
      <p class="ow-intro">
        <b>{{ visit.tenant }}</b> · {{ localTime(visit.startsAt) }}
      </p>
      <OwnerPropertySummary :home="visit.home" />
      <div class="ow-detail-fields">
        <p>
          <span>接待地址</span><b>{{ visit.home.address || '请与租客确认会合地点' }}</b>
        </p>
        <p>
          <span>预约状态</span><b>{{ ownerState(visit.status) }}</b>
        </p>
        <p>
          <span>租客预约款</span><b>{{ amount(5000) }}</b>
        </p>
        <p v-if="visit.status === 'REQUESTED'">
          <span>本次接待需预留到场奖励</span><b>{{ amount(visit.arrivalFen) }}</b>
        </p>
        <p v-if="visit.status === 'ACCEPTED' && visit.paymentDeadline">
          <span>付款截止</span><b>{{ localTime(visit.paymentDeadline) }}</b>
        </p>
      </div>
      <p class="ow-fine-print">
        {{
          visit.status === 'REQUESTED'
            ? onTime
              ? '确认接待后，租客需在 15 分钟内支付预约款。'
              : '距看房开始已不足 15 分钟，请进入预约记录重新安排。'
            : visit.status === 'PAID'
              ? '接待时请核验租客本人出示的一次性到场码。'
              : '可进入预约记录查看后续进度。'
        }}
      </p>
    </template>
    <p v-else class="ow-empty" role="status">正在读取详情…</p>
  </div>
  <footer class="ow-drawer-foot">
    <ChatContactButton v-if="offer && quote && !confirming" type="COOPERATION" :id="quote.id" label="联系创作者"/>
    <template
      v-if="offer && quote && validQuote && (confirming || ['PENDING', 'ACTIVE'].includes(quote.status))"
    >
      <template v-if="confirming"
        ><button class="ow-button ow-secondary" :disabled="busy" @click="confirming = ''">返回核对</button
        ><button class="ow-button ow-primary" :disabled="busy" @click="commit">
          {{ busy ? '正在提交…' : labels[confirming] }}
        </button></template
      >
      <template v-else-if="quote.status === 'PENDING'"
        ><button class="ow-button ow-secondary" @click="confirming = 'reject'">拒绝申请</button
        ><button class="ow-button ow-primary" @click="confirming = 'approve'">
          接受报价 <OutlineIcon name="arrow" :size="16" /></button
      ></template>
      <button v-else class="ow-button ow-secondary" @click="confirming = 'revoke'">撤销授权</button>
    </template>
    <template v-else-if="visit"
      ><RouterLink
        v-if="!busy"
        :to="{ path: '/owner/bookings', query: { id: visit.id } }"
        class="ow-button"
        :class="visit.status === 'REQUESTED' ? 'ow-secondary' : 'ow-primary'"
        >打开预约记录</RouterLink
      >
      <button
        v-if="visit.status === 'REQUESTED'"
        class="ow-button ow-primary"
        :disabled="busy || !onTime"
        @click="commit"
      >
        {{ busy ? '正在提交…' : '确认接待' }}
      </button>
    </template>
    <button v-else class="ow-button ow-secondary" @click="emit('close')">关闭</button>
  </footer>
</template>
