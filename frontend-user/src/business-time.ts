// datetime-local 本身不含时区。平台预约、合作和优惠券按北京时间（UTC+8）填写。
const beijingOffset = 8 * 60 * 60 * 1000

export function beijingInput(instant: number | string) {
  const time = typeof instant === 'number' ? instant : Date.parse(instant)
  if (!Number.isFinite(time)) throw new Error('无法读取时间，请刷新后重试')
  return new Date(time + beijingOffset).toISOString().slice(0, 16)
}

/** 仅在用户实际修改了该分钟时替换原值，避免编辑草稿时截断服务器时间的秒与毫秒。 */
export function beijingInstant(input: string, original?: string) {
  const time = Date.parse(input + ':00+08:00')
  if (
    !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/.test(input) ||
    !Number.isFinite(time) ||
    beijingInput(time) !== input
  )
    throw new Error('请填写有效的北京时间')
  return original && beijingInput(original) === input ? original : new Date(time).toISOString()
}
