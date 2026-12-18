import { describe, expect, it } from 'vitest'
import { beijingInput } from '../../business-time'
import { bookingWindow, initialBookingStart } from './booking-calendar'

describe('预约可选时间', () => {
  it.each([
    ['2026-12-31T22:59:59', '', '2026-12-31T23:59'],
    ['2026-12-31T23:00:00', '', '2027-01-01T00:00'],
    ['2026-12-31T23:22:38', '', '2027-01-01T00:22'],
    ['2026-12-31T23:22:38', '2026-12-31', '2026-12-31T23:59'],
    ['2026-12-31T23:44:00', '2026-12-31', '2026-12-31T23:59'],
    ['2026-12-31T23:44:01', '2026-12-31', '2027-01-01T00:44'],
    ['2028-02-28T23:45:00', '', '2028-02-29T00:45'],
    ['2026-12-31T23:59:59', '2027-01-09', '2027-01-09T00:59'],
    ['2027-01-01T10:19:53', '2027-03-02', '2027-03-02T10:19'],
    ['2027-01-01T10:19:53', '2027-03-03', '2027-01-01T11:19'],
    ['2027-01-01T10:19:53', '2027-02-29', '2027-01-01T11:19'],
  ])('北京时间 %s，选日「%s」得到 %s', (instant, day, result) => {
    const now = Date.parse(instant + '+08:00')
    const proposed = initialBookingStart(now, day)
    expect(beijingInput(proposed)).toBe(result)
    expect(proposed - now).toBeGreaterThanOrEqual(15 * 60_000)
    expect(proposed - now).toBeLessThanOrEqual(60 * 86_400_000)
  })

  it('仅向内取整可选分钟，精确时刻仍依照原有预约和改约边界', () => {
    const now = Date.parse('2026-12-31T23:44:00.001+08:00')
    const range = bookingWindow(now)
    expect(range.earliest).toBe(now + 15 * 60_000)
    expect(range.latest).toBe(now + 60 * 86_400_000)
    expect(beijingInput(range.firstMinute)).toBe('2027-01-01T00:00')
    expect(beijingInput(range.lastMinute)).toBe('2027-03-01T23:44')
    expect(bookingWindow(now - 1).firstMinute).toBe(range.earliest - 1)
  })
})
