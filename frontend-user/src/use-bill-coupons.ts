import { computed, ref, watch, type Ref } from 'vue'
import { request, user } from './api'
import type { RentBill } from './contracts'
import type { Ticket } from './coupons'

/** 订单和通知中的付款确认共用同一套候选、金额与失败重试。 */
export function useBillCoupons(
  bill: Readonly<Ref<RentBill | null | undefined>>,
  credit: Readonly<Ref<number>>,
  eligible: Readonly<Ref<boolean>>,
) {
  const options = ref<Ticket[]>([]),
    couponId = ref(0),
    couponsBusy = ref(false),
    couponError = ref(''),
    refreshOptions = ref(0)
  const needsOptions = computed(
    () =>
      eligible.value &&
      bill.value?.periodNo === 1 &&
      bill.value.status === 'PENDING' &&
      bill.value.amountFen > credit.value,
  )
  watch(
    [
      needsOptions,
      () => bill.value?.id,
      () => bill.value?.amountFen,
      credit,
      refreshOptions,
      () => user.value?.id,
    ],
    async (next, prev, cleanup) => {
      let active = true
      cleanup(() => {
        active = false
      })
      const sameBill = next[1] === prev?.[1] && next[5] === prev?.[5]
      const prevCoupon = sameBill ? couponId.value : 0
      options.value = []
      couponId.value = 0
      couponError.value = ''
      couponsBusy.value = !!needsOptions.value
      if (!needsOptions.value || !bill.value) return
      try {
        const rows = await request<Ticket[]>('/api/me/rent-bills/' + bill.value.id + '/coupons')
        if (!Array.isArray(rows)) throw new Error('可用券读取失败，请重试')
        if (!active) return
        options.value = rows
        if (prevCoupon && rows.some((u) => u.id === prevCoupon)) couponId.value = prevCoupon
        else if (prevCoupon) couponError.value = '所选优惠券已变化，请重新核对。'
      } catch (e) {
        if (active) couponError.value = (e as Error).message
      } finally {
        if (active) couponsBusy.value = false
      }
    },
    { immediate: true },
  )
  const discount = computed(() =>
    bill.value?.status === 'PAID'
      ? (bill.value.couponDiscountFen ?? 0)
      : Math.min(
          Math.max(0, (bill.value?.amountFen ?? 0) - credit.value),
          options.value.find((u) => u.id === couponId.value)?.discountFen ?? 0,
        ),
  )
  return { options, couponId, couponsBusy, couponError, refreshOptions, needsOptions, discount }
}
