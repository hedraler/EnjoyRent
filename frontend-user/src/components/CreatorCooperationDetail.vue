<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { post } from '../api'
import { localTime } from '../types'
import { currency, statusLabel, type ManagedCooperation } from '../creator-management'
import ChatContactButton from './ChatContactButton.vue'
import CreatorDrawer from './CreatorDrawer.vue'
import CreatorPropertyCell from './CreatorPropertyCell.vue'
import OutlineIcon from './OutlineIcon.vue'

const props = defineProps<{ selected: ManagedCooperation | null }>()
const emit = defineEmits<{ close: []; revoked: [] }>()
const actionError = ref(''),
  busy = ref(false),
  confirmingRevoke = ref(false)
let sequence = 0
watch(() => props.selected, () => {
  sequence++
  actionError.value = ''
  confirmingRevoke.value = false
  busy.value = false
})
async function revoke() {
  if (!props.selected || busy.value || !confirmingRevoke.value) return
  const run = ++sequence
  const { id, version } = props.selected.cooperation
  busy.value = true
  actionError.value = ''
  try {
    await post(`/api/cooperations/${id}/revoke`, {
      version,
      reason: '创作者撤销本次合作授权，停止新推广',
    })
    if (run === sequence) emit('revoked')
  } catch (e) {
    if (run === sequence) actionError.value = (e as Error).message
  } finally {
    if (run === sequence) busy.value = false
  }
}
onBeforeUnmount(() => { sequence++ })
</script>
<template>
  <CreatorDrawer
    :open="!!selected"
    title="合作详情"
    :subtitle="
      selected ? `合作 #${selected.cooperation.id} · ${statusLabel(selected.cooperation.status)}` : ''
    "
    :busy="busy"
    @close="emit('close')"
    ><template v-if="selected"
      ><div class="cm-selected-property"><CreatorPropertyCell :property="selected.property" /></div>
      <h3 class="cm-detail-heading">奖励与服务费</h3>
      <div v-for="kind in ['arrival', 'deal'] as const" :key="kind" class="cm-estimate">
        <h3>{{ kind === 'arrival' ? '到场奖励' : '独立成交奖励' }}</h3>
        <div class="cm-detail-pair">
          <span>奖励总额</span><strong>¥{{ currency(selected.cooperation[`${kind}Fen`]) }}</strong>
        </div>
        <div class="cm-detail-pair">
          <span>服务费</span><strong>−¥{{ currency(selected.cooperation[`${kind}FeeFen`]) }}</strong>
        </div>
        <div class="cm-detail-pair net">
          <span>实得金额</span><strong>¥{{ currency(selected.cooperation[`${kind}NetFen`]) }}</strong>
        </div>
      </div>
      <div class="cm-detail-pair">
        <span>授权截止</span><strong>{{ localTime(selected.cooperation.expiresAt) }}</strong>
      </div>
      <div class="cm-detail-contact">
        <OutlineIcon name="message" :size="16" />
        <ChatContactButton type="COOPERATION" :id="selected.cooperation.id" label="联系房东" />
      </div>
      <p v-if="selected.cooperation.reason" class="cm-body-copy">{{ selected.cooperation.reason }}</p>
      <p v-if="selected.cooperation.status === 'PENDING'" class="cm-drawer-note">
        报价已提交，等待房东确认。当前不能发布关联此合作的推广帖。
      </p>
      <p v-if="selected.cooperation.status === 'ACTIVE' && !selected.publishable" class="cm-drawer-note">
        这套房源目前无法推广。已确认的历史记录可在合作房源中查看。
      </p>
      <p v-if="confirmingRevoke" class="cm-drawer-note">
        确认撤销本次合作？撤销后不能再产生新推广，历史内容与奖励记录保留。
      </p>
      <p v-if="actionError" class="cw-error" role="alert">{{ actionError }}</p></template
    ><template #footer
      ><button
        v-if="selected && ['ACTIVE', 'PENDING'].includes(selected.cooperation.status)"
        class="cm-button"
        :disabled="busy"
        @click="confirmingRevoke ? revoke() : (confirmingRevoke = true)"
      >
        {{ busy ? '处理中…' : confirmingRevoke ? '确认撤销合作' : '撤销合作' }}</button
      ><RouterLink
        v-if="selected?.publishable && !confirmingRevoke"
        class="cm-button primary"
        :to="`/creator/publish?cooperationId=${selected.cooperation.id}`"
        >发布推广帖</RouterLink
      ><button v-else class="cm-button" :disabled="busy" @click="emit('close')">关闭</button></template
    ></CreatorDrawer
  >
</template>
