export interface DiscoveryUnit {
  unitId: number
  name: string
  area: number
  monthlyRentFen: number
  previouslyCooperated: boolean
}
export interface DiscoveryProperty {
  propertyId: number
  title: string
  city: string
  district: string
  community: string
  rentalMode: 'WHOLE' | 'ROOM'
  photoFileIds: number[]
  ownerName: string
  updatedAt: string
  units: DiscoveryUnit[]
}
export interface DiscoveryRegion {
  city: string
  district: string
}
export interface DiscoveryFilters {
  city: string
  district: string
  mode: string
  budget: string
  includePast: boolean
  sort: string
}
export const emptyDiscoveryFilters = (): DiscoveryFilters => ({
  city: '',
  district: '',
  mode: '',
  budget: '',
  includePast: false,
  sort: 'recommended',
})
export const rentLabel = (fen: number) => (fen / 100).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
export const budgetOptions = [
  { value: '', label: '不限租金' },
  { value: '0-150000', label: '¥1,500 以下' },
  { value: '150000-400000', label: '¥1,500–4,000' },
  { value: '150000-250000', label: '¥1,500–2,500' },
  { value: '250000-400000', label: '¥2,500–4,000' },
  { value: '400000-', label: '¥4,000 以上' },
]

/** 仅保存本人此标签页的浏览条件与位置，不缓存房源或授权结果。 */
export function restoreDiscovery(key: string) {
  const fallback = { filters: emptyDiscoveryFilters(), page: 1, scroll: 0 }
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) || 'null')
    if (!saved?.filters) return fallback
    const filters = saved.filters
    for (const field of ['city', 'district'] as const)
      if (typeof filters[field] !== 'string' || filters[field].length > 50)
        return fallback
    if (
      !['', 'WHOLE', 'ROOM'].includes(filters.mode) ||
      !budgetOptions.some((option) => option.value === filters.budget) ||
      !['recommended', 'updated', 'rent'].includes(filters.sort) ||
      typeof filters.includePast !== 'boolean'
    )
      return fallback
    return {
      filters: { city: filters.city, district: filters.district, mode: filters.mode, budget: filters.budget, includePast: filters.includePast, sort: filters.sort } as DiscoveryFilters,
      page: Number.isInteger(saved.page) && saved.page >= 1 && saved.page <= 10000 ? saved.page : 1,
      scroll: Number.isFinite(saved.scroll) && saved.scroll >= 0 ? saved.scroll : 0,
    }
  } catch {
    return fallback
  }
}
