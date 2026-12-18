import { describe, expect, it } from 'vitest'
import { beijingInput, beijingInstant } from './business-time'

describe('北京时间表单', () => {
  it('跨年零点按东八区回填，可从毫秒时间戳与带时区字符串读取', () => {
    const value = '2026-12-31T16:00:00.000Z'
    expect(beijingInput(value)).toBe('2027-01-01T00:00')
    expect(beijingInput(Date.parse(value))).toBe('2027-01-01T00:00')
    expect(beijingInput('2026-12-31T08:00:00-08:00')).toBe('2027-01-01T00:00')
    expect(beijingInstant('2027-01-01T00:00')).toBe(value)
  })
  it('闰日和海外夏令时切换不影响北京时间', () => {
    expect(beijingInstant('2028-02-29T23:59')).toBe('2028-02-29T15:59:00.000Z')
    expect(beijingInstant('2027-03-14T02:30')).toBe('2027-03-13T18:30:00.000Z')
    expect(beijingInstant('2027-11-07T01:30')).toBe('2027-11-06T17:30:00.000Z')
  })
  it('保留未编辑的秒和毫秒，改动分钟后以表单为准', () => {
    const original = '2027-03-01T16:00:41.413Z'
    expect(beijingInstant('2027-03-02T00:00', original)).toBe(original)
    expect(beijingInstant('2027-03-02T00:01', original)).toBe('2027-03-01T16:01:00.000Z')
  })
  it('拒绝空值、不存在的日期和自动滚动到次日的小时', () => {
    for (const value of ['', '2027-02-29T10:30', '2027-03-01T24:00', '2027-03-01T10:30Z']) {
      expect(() => beijingInstant(value)).toThrow('请填写有效的北京时间')
    }
    expect(() => beijingInput('无效时间')).toThrow('无法读取时间')
  })
})
