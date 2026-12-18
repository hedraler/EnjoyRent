<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { contractState } from '../../contracts'
import { stateName, type Booking, type Intent, type Reward } from '../../journey'
import { readOwnerPages, type ReceptionBooking } from '../../owner-reception'
import OfflineIntent from './OfflineIntent.vue'
import OutlineIcon from '../OutlineIcon.vue'

const props = defineProps<{ record: ReceptionBooking; latestArrival?: Booking; disabled: boolean }>()
const emit = defineEmits<{ busy: [value: boolean]; updated: [booking: Booking] }>()
const unitIntents = ref<Intent[]>([])
const occupying = computed(() =>
  unitIntents.value.find((item) => ['DRAFT', 'REVIEW', 'DISPUTED', 'ACTIVE'].includes(item.status)),
)
const intents = computed(() =>
  unitIntents.value.filter(
    (item) =>
      item.bookingId === props.record.id ||
      (item === occupying.value && item.tenantUserId === props.record.tenantUserId),
  ),
)
const rewards = ref<Reward[]>([])
const loading = ref(true),
  intentError = ref(''),
  rewardError = ref(''),
  retry = ref(0)
watch(
  [() => props.record.id, () => props.record.version, retry],
  async (_, __, onCleanup) => {
    const controller = new AbortController()
    onCleanup(() => controller.abort())
    const { id, ownerUserId, unitId } = props.record
    unitIntents.value = []
    rewards.value = []
    loading.value = true
    intentError.value = ''
    rewardError.value = ''
    const [intentList, rewardList] = await Promise.allSettled([
      readOwnerPages<Intent>('/api/intents', controller.signal),
      readOwnerPages<Reward>('/api/rewards', controller.signal),
    ])
    if (controller.signal.aborted) return
    if (intentList.status === 'fulfilled')
      unitIntents.value = intentList.value.filter(
        (item) => item.ownerUserId === ownerUserId && item.unitId === unitId,
      )
    else intentError.value = '合同与成交记录读取失败：' + intentList.reason.message
    if (rewardList.status === 'fulfilled')
      rewards.value = rewardList.value.filter(
        (item) => item.ownerUserId === ownerUserId && item.bookingId === id,
      )
    else rewardError.value = '奖励记录读取失败：' + rewardList.reason.message
    loading.value = false
  },
  { immediate: true },
)
const alreadyRewarded = computed(() => unitIntents.value.some((item) =>
  item.bookingId === props.latestArrival?.id && item.status === 'ENDED' && (item.source?.dealFen ?? 0) > 0))
const eligible = computed(() => props.record.status === 'ARRIVED' && !loading.value &&
  !intentError.value && !alreadyRewarded.value)
const invite = computed(() => {
  const item = occupying.value
  return eligible.value && (!item || (item.status === 'DRAFT' && !item.contractId &&
    item.bookingId === props.record.id && !item.tenantConfirmed && !item.ownerConfirmed &&
    Date.parse(item.deadline) > Date.now()))
})
const canStartOffline = computed(() => eligible.value && !occupying.value)
</script>
<template>
  <div class="ob-related">
    <small v-if="loading" role="status">正在读取关联合同与成交记录…</small>
    <template v-else>
      <div v-if="intentError || rewardError" role="alert">
        {{ [intentError, rewardError].filter(Boolean).join('。') }}
        <button type="button" @click="retry++">重试关联记录</button>
      </div>
      <template v-for="i in intents" :key="i.id">
        <RouterLink v-if="i.contractId" :to="{ path: '/owner/contracts', query: { id: i.contractId } }">
          <OutlineIcon name="file" :size="15" /> 合同 #{{ i.contractId
          }}{{ i.contractStatus ? ' · ' + contractState(i.contractStatus) : '' }}
        </RouterLink>
        <RouterLink
          v-if="i.contractId && i.firstBillId"
          :to="{ path: '/owner/contracts', query: { id: i.contractId, bill: i.firstBillId } }"
        >
          查看首租账单
        </RouterLink>
        <RouterLink :to="{ path: '/owner/bookings', query: { tab: 'intents', id: i.id } }">
          成交意向 #{{ i.id }} · {{ stateName(i.status) }}
        </RouterLink>
      </template>
      <RouterLink
        v-for="r in rewards"
        :key="'reward' + r.id"
        :to="{ path: '/owner/bookings', query: { tab: 'rewards', id: r.id } }"
      >
        {{ r.kind === 'ARRIVAL_REWARD' ? '到场奖励' : '成交奖励' }} #{{ r.id }} · {{ stateName(r.status) }}
      </RouterLink>
      <RouterLink
        v-if="invite"
        class="ob-invite"
        :to="{ path: '/owner/contracts', query: { bookingId: record.id, version: record.version } }"
      >
        <OutlineIcon name="file" :size="17" />发送合同签约邀请
      </RouterLink>
      <small
        v-if="occupying && occupying.tenantUserId !== record.tenantUserId && record.status === 'ARRIVED'"
      >
        该出租单元已有其他有效意向或租赁。
      </small>
      <small v-else-if="alreadyRewarded">该预约已产生成交奖励，请在新的有效到场后发起意向。</small>
    </template>
    <OfflineIntent
      :record="record"
      :latest-arrival="latestArrival"
      :available="canStartOffline"
      :disabled="disabled"
      @busy="emit('busy', $event)"
      @updated="emit('updated', $event)"
      @reload="retry++"
    />
  </div>
</template>
<style scoped>
.ob-related {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
  color: var(--ob-muted);
}
.ob-related a,
.ob-related button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 0;
  color: var(--ob-mint);
  font-size: 13px;
  background: transparent;
  border: 0;
}
.ob-related a:hover {
  text-decoration: underline;
}
.ob-related a.ob-invite {
  padding: 9px 16px;
  background: var(--ob-mint);
  color: var(--ob-on-accent, #0f2d26);
  border-radius: 5px;
  font-weight: 650;
}
</style>
