<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { isNavigationFailure, NavigationFailureType, useRouter, type RouteLocationRaw } from 'vue-router'
import { user } from '../api'
import { chatRequest } from '../chat-workspace'
import { timestamp } from '../business-notices'
import { money, type Page } from '../types'
import {
  homeLayout,
  homeName,
  ownerApi,
  useOwnerRead,
  type OwnerInbox,
  type OwnerNotice,
  type OwnerOffer,
  type OwnerPanel,
  type OwnerVisit,
} from '../owner-workspace'
import OwnerRecordDetail from './OwnerRecordDetail.vue'
import OwnerHomePhoto from './OwnerHomePhoto.vue'
import OwnerCertificationForm from './OwnerCertificationForm.vue'
import OwnerCertificationRecords from './OwnerCertificationRecords.vue'
import OutlineIcon from './OutlineIcon.vue'
import PaginationBar from './PaginationBar.vue'
const props = defineProps<{ panel: OwnerPanel | null }>()
const emit = defineEmits<{
  open: [panel: OwnerPanel]
  close: []
  saved: [message: string]
  read: []
  reopen: []
  stale: []
}>()
const router = useRouter(),
  dialog = ref<HTMLDialogElement>(),
  closeButton = ref<HTMLButtonElement>()
const page = ref(1),
  busy = ref(false),
  actionError = ref('')
const listKind = computed(() => props.panel?.kind)
const offers = useOwnerRead<Page<OwnerOffer>>(() =>
  listKind.value === 'offers' ? `${ownerApi}/offers?status=PENDING&page=${page.value}&size=8` : '',
)
const visits = useOwnerRead<Page<OwnerVisit>>(() =>
  listKind.value === 'requests' ? `${ownerApi}/requests?page=${page.value}&size=8` : '',
)
const notices = useOwnerRead<OwnerInbox>(() =>
  listKind.value === 'notices' ? `${ownerApi}/notices?page=${page.value}&size=8` : '',
)
const listing = computed(() =>
  listKind.value === 'offers' ? offers : listKind.value === 'requests' ? visits : notices,
)
const paging = computed(() => offers.data.value ?? visits.data.value ?? notices.data.value?.notices)
const sections = {
  offers: '推广合作　/　待确认',
  offer: '推广合作　/　申请详情',
  requests: '接待预约　/　待确认',
  visit: '接待预约　/　接待详情',
  home: '房源管理　/　房源摘要',
  housingCertification: '房源管理　/　住房认证',
  notices: '房东工作台　/　业务通知',
}
const titles = { offers: '待确认的报价', requests: '待确认的预约', notices: '业务通知' }
const subjects = {
  COOPERATION: '合作申请',
  BOOKING: '看房预约',
  INTENT: '成交意向',
  CONTRACT: '租赁合同',
  RENT_BILL: '租金账单',
  REWARD: '推广奖励',
}
let source: HTMLElement | null = null
watch(
  () => props.panel,
  async (panel) => {
    busy.value = false
    actionError.value = ''
    page.value = 1
    if (!panel) {
      dialog.value?.close()
      return
    }
    if (!dialog.value?.open) {
      source = document.activeElement instanceof HTMLElement ? document.activeElement : null
      dialog.value?.showModal()
    }
    await nextTick()
    closeButton.value?.focus({ preventScroll: true })
  },
  { flush: 'post' },
)
function close() {
  if (!busy.value) emit('close')
}
function restoreFocus() {
  if (props.panel) return
  const fallback = document.querySelector<HTMLElement>('.ow-canvas')
  ;(source?.isConnected ? source : fallback)?.focus({ preventScroll: true })
}
let mounted = true
onBeforeUnmount(() => {
  mounted = false
  dialog.value?.close()
})
async function goToNotice(target: RouteLocationRaw) {
  const failure = await router.push(target)
  if (isNavigationFailure(failure, NavigationFailureType.duplicated)) emit('reopen')
  emit('close')
}
async function openNotice(n: OwnerNotice) {
  if (busy.value) return
  const origin = props.panel,
    actor = user.value?.id
  busy.value = true
  actionError.value = ''
  try {
    if (!n.readAt) await chatRequest('OWNER', `/api/notifications/${n.id}/read`, {})
    if (!mounted || origin !== props.panel || actor !== user.value?.id) return
    emit('read')
    switch (n.kind) {
      case 'COOPERATION':
        emit('open', { kind: 'offer', id: n.recordId })
        break
      case 'BOOKING':
        await goToNotice({ path: '/owner/bookings', query: { id: n.recordId } })
        break
      case 'RENT_BILL':
      case 'CONTRACT': {
        const id = n.kind === 'CONTRACT' ? n.recordId : n.contractId
        if (!id) throw new Error('关联的合同暂不可用')
        await goToNotice({
          path: '/owner/contracts',
          query: { id, ...(n.kind === 'RENT_BILL' ? { bill: n.recordId } : {}) },
        })
        break
      }
      case 'INTENT':
      case 'REWARD':
        await goToNotice({
          path: '/owner/bookings',
          query: { tab: n.kind === 'INTENT' ? 'intents' : 'rewards', id: n.recordId },
        })
        break
    }
  } catch (e) {
    if (mounted && origin === props.panel) actionError.value = (e as Error).message
  } finally {
    if (mounted) busy.value = false
  }
}
</script>
<template>
  <dialog
    ref="dialog"
    class="ow-drawer"
    :class="{ 'ow-cert-drawer': panel?.kind === 'housingCertification' }"
    aria-labelledby="ow-drawer-title"
    @cancel.prevent="close"
    @click="$event.target === dialog && close()"
    @close="restoreFocus"
  >
    <div v-if="panel" class="ow-drawer-shell">
      <header class="ow-drawer-top">
        <span>{{ sections[panel.kind] }}</span
        ><button ref="closeButton" class="ow-icon-btn" aria-label="关闭详情" :disabled="busy" @click="close">
          <OutlineIcon name="close" :size="18" />
        </button>
      </header>
      <OwnerRecordDetail
        v-if="panel.kind === 'visit' || panel.kind === 'offer'"
        :key="panel.kind + panel.id"
        :kind="panel.kind"
        :id="panel.id"
        @busy="busy = $event"
        @close="close"
        @saved="emit('saved', $event)"
        @stale="emit('stale')"
      />
      <section v-else-if="panel.kind === 'housingCertification'" class="ow-drawer-body owner-cert">
        <header class="ow-cert-heading">
          <h2 id="ow-drawer-title">新增住房认证</h2>
          <OwnerCertificationRecords :owner="true" :disabled="busy" />
        </header>
        <p class="ow-intro">审核人员将使用你已认证的真实姓名核对证书上的权利人。</p>
        <OwnerCertificationForm
          :owner="true"
          @busy="busy = $event"
          @submitted="emit('saved', '新增住房认证已提交，可在申请记录中查看审核进度。')"
        />
      </section>
      <template v-else-if="panel.kind === 'home'">
        <div class="ow-drawer-body">
          <div class="ow-drawer-ref">
            房源 #{{ panel.home.propertyId }} ·
            {{ [panel.home.city, panel.home.district].filter(Boolean).join(' · ') }}
          </div>
          <h2 id="ow-drawer-title">{{ panel.home.title }}</h2>
          <OwnerHomePhoto class="ow-detail-photo" :id="panel.home.photoId" :title="panel.home.title" />
          <div class="ow-detail-fields">
            <p>
              <span>详细地址</span><b>{{ panel.home.address || '待补充' }}</b>
            </p>
            <p>
              <span>出租方式</span><b>{{ homeLayout(panel.home) || '待补充' }}</b>
            </p>
            <p>
              <span>挂牌月租</span
              ><b>{{
                panel.home.rentFen == null
                  ? '待补充'
                  : '¥' + money(panel.home.rentFen) + (panel.home.units > 1 ? ' 起' : '')
              }}</b>
            </p>
          </div>
        </div>
        <footer class="ow-drawer-foot">
          <RouterLink
            class="ow-button ow-primary"
            :to="{ path: '/owner/properties', query: { id: panel.home.propertyId } }"
            >管理这套房源</RouterLink
          >
        </footer>
      </template>
      <template v-else>
        <div class="ow-drawer-body">
          <div v-if="paging" class="ow-drawer-ref">
            共 {{ paging.total }} {{ panel.kind === 'offers' ? '份申请' : '条记录' }}
          </div>
          <h2 id="ow-drawer-title">{{ titles[panel.kind as keyof typeof titles] }}</h2>
          <p v-if="actionError" class="ow-feedback" role="alert">{{ actionError }}</p>
          <p v-if="listing.error.value" class="ow-feedback" role="alert">
            {{ listing.error.value }} <button @click="listing.reload()">重新加载</button>
          </p>
          <p v-else-if="listing.loading.value" class="ow-empty" role="status">正在读取…</p>
          <div v-else-if="paging?.items.length" class="ow-inbox-items">
            <button
              v-for="o in offers.data.value?.items"
              :key="o.quote.id"
              class="ow-inbox-item"
              @click="emit('open', { kind: 'offer', id: o.quote.id })"
            >
              <OwnerHomePhoto class="ow-offer-thumb" :id="o.home.photoId" :title="o.home.title" /><span
                class="ow-row-copy"
                ><strong>{{ o.creator }}</strong
                ><small>{{ homeName(o.home) }} · #{{ o.quote.id }}</small></span
              >核对报价 <OutlineIcon name="next" :size="15" />
            </button>
            <button
              v-for="v in visits.data.value?.items"
              :key="v.id"
              class="ow-inbox-item"
              @click="emit('open', { kind: 'visit', id: v.id })"
            >
              <span class="ow-row-copy"
                ><strong>{{ v.tenant }} · {{ homeName(v.home) }}</strong
                ><small>{{ timestamp(v.startsAt) }} · #{{ v.id }}</small></span
              >查看预约 <OutlineIcon name="next" :size="15" />
            </button>
            <button
              v-for="n in notices.data.value?.notices.items"
              :key="n.id"
              class="ow-inbox-item"
              :disabled="busy"
              @click="openNotice(n)"
            >
              <span class="ow-row-copy"
                ><strong>{{ n.title }}</strong
                ><small>{{ subjects[n.kind] }} #{{ n.recordId }} · {{ timestamp(n.createdAt) }}</small></span
              ><span :class="{ 'ow-unread': !n.readAt }">{{ n.readAt ? '已读' : '未读' }}</span
              ><OutlineIcon name="next" :size="15" />
            </button>
          </div>
          <p v-else class="ow-empty">
            {{ panel.kind === 'notices' ? '暂无房东业务通知。' : '当前待办已处理完。' }}
          </p>
          <PaginationBar
            v-if="paging"
            :page="paging.page"
            :size="paging.size"
            :total="paging.total"
            @change="page = $event"
          />
        </div>
        <footer class="ow-drawer-foot">
          <button class="ow-button ow-secondary" :disabled="busy" @click="close">关闭</button>
        </footer>
      </template>
    </div>
  </dialog>
</template>
