import { describe, expect, it } from 'vitest'
import { canPayBill, inclusiveEnd, type LeaseContract, type RentBill } from './contracts'

const first = { id: 1, periodNo: 1, status: 'PENDING' } as RentBill
const second = { id: 2, periodNo: 2, status: 'PENDING' } as RentBill
const contract = {
  tenantUserId: 7,
  status: 'SIGNED',
  deadline: '2028-02-01T00:00:00Z',
  bills: [first, second],
} as LeaseContract
describe('合同签署与分期租金', () => {
  it('仅本人在模拟环境和首付截止前可以支付首期', () => {
    const now = Date.parse('2028-01-31T00:00:00Z')
    expect(canPayBill(contract, first, 7, true, now)).toBe(true)
    expect(canPayBill(contract, first, 8, true, now)).toBe(false)
    expect(canPayBill(contract, first, 7, false, now)).toBe(false)
    expect(canPayBill(contract, first, 7, true, Date.parse(contract.deadline))).toBe(false)
    expect(canPayBill({ ...contract, status: 'PENDING_SIGNATURE' }, first, 7, true, now)).toBe(false)
  })
  it('未付首期不能跳到后续账单，生效后按期主动支付', () => {
    expect(canPayBill({ ...contract, status: 'ACTIVE' }, second, 7, true)).toBe(false)
    const active = { ...contract, status: 'ACTIVE', bills: [{ ...first, status: 'PAID' }, second] }
    expect(canPayBill(active, second, 7, true)).toBe(true)
    expect(canPayBill({ ...active, status: 'CANCELLED' }, second, 7, true)).toBe(false)
    expect(canPayBill(active, { ...second, status: 'PAID' }, 7, true)).toBe(false)
  })
  it('租期右端显示为最后一天，正确处理闰年和跨年', () => {
    expect(inclusiveEnd('2028-03-01')).toBe('2028-02-29')
    expect(inclusiveEnd('2029-01-01')).toBe('2028-12-31')
  })
})
