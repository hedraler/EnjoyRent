import { toFen } from './journey'

type LinkedRent = string | null | (string | null)[] | undefined

/** 分享链接和月租弹窗使用相同的金额精度与上限。无效的边界不能被当作“不限”。 */
function amount(value: LinkedRent, label: string) {
  if (Array.isArray(value)) return { input: '', error: '月租参数重复，请重新选择月租范围。' }
  const input = value?.trim() ?? ''
  if (!input) return { input }
  try {
    return { input, fen: toFen(input) }
  } catch {
    return { input: '', error: label + '应在 0 至 100 万元之间，最多保留两位小数。' }
  }
}

export function rentRange(minRent: LinkedRent, maxRent: LinkedRent) {
  const low = amount(minRent, '最低月租')
  const high = amount(maxRent, '最高月租')
  const reversed = low.fen !== undefined && high.fen !== undefined && low.fen > high.fen
  return {
    minRent: low.input, maxRent: high.input,
    minRentFen: low.fen, maxRentFen: high.fen,
    error: low.error || high.error || (reversed ? '最低月租不能大于最高月租' : ''),
    focus: !low.error && high.error ? 1 : 0,
  }
}
