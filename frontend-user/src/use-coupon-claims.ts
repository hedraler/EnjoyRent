import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { hasRole, post, request, user } from './api'
import { type Activity, type CampaignFeed, type ClaimResult, type Offer } from './coupons'

type Listed = Offer & Partial<Pick<Activity, 'ownerName' | 'ownerId' | 'remaining'>>
const endpoint = '/api/coupon-campaigns'
const path = (id: number) => endpoint + '/' + id + '/claims'
const waits = [300, 500, 800, 1300, 2000, 3000]

/** One request per admission. Losing an acknowledgement only permits a read of the original claim. */
export function useCouponClaims(property?: () => number, pageSize: () => number = () => 3) {
  const route = useRoute(), router = useRouter()
  const items = ref<Listed[]>([])
  const errors = ref<Record<number, string>>({})
  const busy = ref<Record<number, boolean>>({})
  const page = ref(1), pages = ref(1), error = ref(''), loading = ref(false)
  const now = ref(Date.now())
  const focus = computed(() => Number(route.query.campaign) || 0)
  const timers = new Map<number, ReturnType<typeof setTimeout>>()
  let generation = 0, offset = 0
  let controller: AbortController
  function cancel() {
    generation++
    controller?.abort()
    timers.forEach(timer => clearTimeout(timer))
    timers.clear()
  }
  function update(row: Listed, result: ClaimResult) {
    if (result.status === 'SUCCESS' && !result.couponId) throw new Error('到账信息待确认，请重新查单。')
    if (result.claimId && row.claimId && result.claimId !== row.claimId) throw new Error('领取编号已变化，请刷新核对。')
    row.state = result.status
    row.claimId = result.claimId
    errors.value[row.id] = result.reason || ''
  }
  async function poll(row: Listed, epoch: number, attempt: number) {
    if (generation !== epoch || !row.claimId || !user.value) return
    busy.value[row.id] = true
    try {
      const result = await request<ClaimResult>(path(row.id) + '/' + row.claimId, { signal: controller.signal })
      if (generation !== epoch) return
      update(row, result)
      if (result.status !== 'PROCESSING') return
      if (attempt >= waits.length) {
        errors.value[row.id] = '已受理，仍在发券。稍后可查进度。'
        return
      }
      timers.set(row.id, setTimeout(() => void poll(row, epoch, attempt + 1), waits[attempt]))
    } catch (cause) {
      if (generation === epoch) errors.value[row.id] = (cause as Error).message
    } finally {
      if (generation === epoch && (row.state !== 'PROCESSING' || errors.value[row.id])) busy.value[row.id] = false
    }
  }
  async function load(target = page.value, selected = 0) {
    cancel()
    controller = new AbortController()
    const epoch = generation
    loading.value = true
    errors.value = {}
    busy.value = {}
    error.value = ''
    const init = { signal: controller.signal }
    try {
      if (property) {
        const rows = await request<Offer[]>('/api/properties/' + property() + '/coupons', init)
        if (epoch !== generation) return
        if (!Array.isArray(rows) || rows.some(row => !row || !Number.isSafeInteger(row.id)))
          throw new Error('暂时无法读取房东优惠券，请刷新状态。')
        items.value = rows
      } else {
        const started = Date.now()
        const data = await request<CampaignFeed>(endpoint + '?page=' + target + '&size=' + pageSize() +
          (selected ? '&focus=' + selected : ''), init)
        if (epoch !== generation) return
        if (!Array.isArray(data?.items) || !data.claims || !Number.isFinite(Date.parse(data.serverTime)) ||
            !Number.isSafeInteger(data.size) || data.size < 1 || !Number.isSafeInteger(data.total) ||
            data.total < 0 || !Number.isSafeInteger(data.page) || data.page < 1)
          throw new Error('暂时无法读取限时活动，请稍后重试。')
        offset = Date.parse(data.serverTime) - (Date.now() + started) / 2
        now.value = Date.now() + offset
        pages.value = Math.max(1, Math.ceil(data.total / data.size))
        if (data.page > pages.value) return void load(pages.value)
        page.value = data.page
        items.value = data.items.map(item => {
          const row: Listed = { ...item, claimId: null }
          const receipt = data.claims[item.id]
          if (receipt) update(row, receipt)
          return row
        })
        if (selected && !items.value.some(row => row.id === selected)) error.value = '所选活动已结束或停止发放。'
      }
      for (const row of items.value) if (row.state === 'PROCESSING' && row.claimId) void poll(row, epoch, 0)
    } catch (cause) {
      if (epoch === generation) { items.value = []; error.value = (cause as Error).message }
    } finally {
      if (epoch === generation) loading.value = false
    }
  }
  async function claim(row: Listed) {
    if (busy.value[row.id] || loading.value) return
    if (!user.value) {
      const redirect = router.resolve({ path: route.path, query: { ...route.query, campaign: row.id } }).fullPath
      return void router.push({ path: '/login', query: { redirect } })
    }
    if (!hasRole('TENANT')) { errors.value[row.id] = '请使用租客身份领取。'; return }
    const epoch = generation
    errors.value[row.id] = ''
    if (row.claimId && row.state === 'PROCESSING') return void poll(row, epoch, 0)
    if (row.state !== 'AVAILABLE') return
    busy.value[row.id] = true
    try {
      const answer = await post<ClaimResult>(path(row.id), {})
      if (generation !== epoch) return
      update(row, answer)
      if (answer.status === 'PROCESSING') {
        if (row.remaining != null) row.remaining = Math.max(0, row.remaining - 1)
        void poll(row, epoch, 0)
      }
    } catch (cause) {
      if (generation === epoch) {
        errors.value[row.id] = (cause as Error).message + ' 请刷新核对领取状态。'
        row.state = 'PAUSED'
      }
    } finally {
      if (generation === epoch && (row.state as string) !== 'PROCESSING') busy.value[row.id] = false
    }
  }
  let nextCheck = 0
  const tick = setInterval(() => {
    now.value = Date.now() + offset
    // When the activity opens the server moves it to a different page. Follow the visible
    // activity by id, even if the transition happened while another claim was in progress.
    const opened = items.value.filter(row => row.state === 'UPCOMING' &&
      Date.parse(row.claimStart) <= now.value && Date.parse(row.claimEnd) > now.value)
    if (opened.length && Date.now() >= nextCheck && !loading.value && !Object.values(busy.value).some(Boolean)) {
      nextCheck = Date.now() + 2500
      const target = opened.find(row => row.id === focus.value) ?? opened[0]
      void load(page.value, target.id)
    }
    for (const row of items.value) {
      if (['AVAILABLE', 'UPCOMING', 'SOLD_OUT'].includes(row.state) && Date.parse(row.claimEnd) <= now.value)
        row.state = 'ENDED'
    }
  }, 1000)
  watch([() => user.value?.id, () => property?.(), focus], () => {
    items.value = []
    void load(1, focus.value)
  }, { immediate: true, flush: 'sync' })
  onBeforeUnmount(() => { cancel(); clearInterval(tick) })
  return { items, page, pages, error, loading, busy, errors, now, focus, load, claim }
}
