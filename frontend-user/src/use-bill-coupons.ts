import { computed, onScopeDispose, ref, shallowRef, watch, type Ref } from 'vue'
import { request, user } from './api'
import type { RentBill } from './contracts'
import type { CouponOption, CouponOptions } from './coupons'

/** 选券、换券、金额和失效处理共用同一服务端报价。选择仅保存在当前用户的当前账单内。 */
export function useBillCoupons(
  bill: Readonly<Ref<RentBill | null | undefined>>,
  credit: Readonly<Ref<number>>,
  allowed: Readonly<Ref<boolean>>,
) {
  const options = shallowRef<CouponOption[]>([])
  const quote = shallowRef<CouponOptions>()
  const selected = shallowRef<CouponOption>()
  const couponId = computed(() => selected.value?.ticket.id ?? 0)
  const couponsBusy = ref(false), couponError = ref(''), refreshOptions = ref(0)
  const needsOptions = computed(() => allowed.value && bill.value?.status === 'PENDING')
  const discount = computed(() => bill.value?.status === 'PAID'
    ? bill.value.couponDiscountFen ?? 0 : selected.value?.actualDiscountFen ?? 0)
  const payable = computed(() => bill.value?.status === 'PAID' ? bill.value.paidFen :
    selected.value?.payableFen ?? quote.value?.payableFen ?? Math.max(0, (bill.value?.amountFen ?? 0) - credit.value))
  let epoch = 0, seenBill = 0, seenUser: number | undefined
  let previous: CouponOption | undefined
  let controller: AbortController | undefined
  let expiry: ReturnType<typeof setTimeout> | undefined
  function stop() {
    epoch++
    controller?.abort()
    clearTimeout(expiry)
  }
  function choose(id: number) {
    if (couponsBusy.value) return
    if (!id) { selected.value = previous = undefined; return }
    const option = options.value.find(o => o.ticket.id === id && o.eligible)
    if (option) selected.value = previous = option
  }
  function scheduleExpiry() {
    clearTimeout(expiry)
    if (!quote.value) return
    const server = Date.parse(quote.value.serverTime)
    const due = Math.min(...options.value.filter(o => o.eligible).map(o => Date.parse(o.ticket.useUntil)))
    if (Number.isFinite(due)) expiry = setTimeout(() => refreshOptions.value++, Math.max(50, Math.min(2147483000, due - server + 20)))
  }
  async function load(page: number) {
    if (!bill.value || !needsOptions.value || !user.value || couponsBusy.value) return
    const id = bill.value.id
    const token = epoch
    controller = new AbortController()
    couponsBusy.value = true
    couponError.value = ''
    try {
      const data = await request<CouponOptions>('/api/me/rent-bills/' + id + '/coupon-options?page=' + page + '&size=20',
        { signal: controller.signal })
      if (token !== epoch) return
      if (data.billId !== id || data.page !== page || !Array.isArray(data.items) || data.amountFen !== bill.value?.amountFen ||
        data.creditFen !== credit.value || data.amountFen !== data.creditFen + data.payableFen ||
        data.items.some(o => o.payableFen + o.actualDiscountFen !== data.payableFen || !Number.isSafeInteger(o.payableFen) || o.payableFen < 0))
        throw new Error('账单或抵扣金额已变化，请重新读取订单后确认。')
      if (page > 1 && (quote.value?.total !== data.total || quote.value.eligibleCount !== data.eligibleCount ||
        data.items.some(o => options.value.some(old => old.ticket.id === o.ticket.id))))
        throw new Error('持券状态已更新，请重新读取优惠券。')
      options.value = page === 1 ? data.items : [...options.value, ...data.items]
      quote.value = data
      if (previous) {
        const match = options.value.find(o => o.ticket.id === previous?.ticket.id && o.eligible)
        if (!match || previous.actualDiscountFen !== match.actualDiscountFen || previous.payableFen !== match.payableFen) {
          selected.value = previous = undefined
          couponError.value = '所选优惠券或实付金额已变化，请重新核对，确认后再支付。'
        } else selected.value = match
      }
      scheduleExpiry()
    } catch (cause) {
      if (token === epoch) couponError.value = (cause as Error).message
    } finally {
      if (token === epoch) couponsBusy.value = false
    }
  }
  watch([() => bill.value?.id, () => bill.value?.status, () => bill.value?.amountFen, credit,
    needsOptions, refreshOptions, () => user.value?.id], () => {
    stop()
    if (seenUser !== user.value?.id || (bill.value && seenBill !== bill.value.id) || bill.value?.status === 'PAID')
      previous = undefined
    seenUser = user.value?.id
    if (bill.value) seenBill = bill.value.id
    quote.value = selected.value = undefined
    options.value = []
    couponsBusy.value = false
    couponError.value = ''
    void load(1)
  }, { immediate: true })
  onScopeDispose(stop)
  const picker = computed(() => ({
    billId: bill.value?.id, shown: needsOptions.value, items: options.value, id: couponId.value, discount: discount.value,
    total: quote.value?.total ?? 0, eligible: quote.value?.eligibleCount ?? 0, loading: couponsBusy.value,
    error: couponError.value, choose, reload: () => refreshOptions.value++, more: () => load((quote.value?.page ?? 0) + 1),
  }))
  return { picker, couponId, couponsBusy, couponError, refreshOptions, discount, payable }
}

export type Picker = ReturnType<typeof useBillCoupons>['picker']['value']
