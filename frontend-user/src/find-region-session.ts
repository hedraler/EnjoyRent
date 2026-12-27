import type { Region } from './location'

const key = 'enjoy-rent.find.region'
let lastRegion: Region | null = null

export function rememberFindRegion({ province, city, district }: Region) {
  lastRegion = { province, city, district }
  try {
    sessionStorage.setItem(key, JSON.stringify(lastRegion))
  } catch {
    // 存储不可用时，站内往返仍能恢复本次选择。
  }
}

export function enterFind(link: Region, explicitFilters = false) {
  let previous = lastRegion
  try {
    const saved = JSON.parse(sessionStorage.getItem(key) ?? 'null')
    if (
      saved &&
      typeof saved.province === 'string' &&
      typeof saved.city === 'string' &&
      typeof saved.district === 'string'
    ) {
      previous = { province: saved.province, city: saved.city, district: saved.district }
    }
  } catch {
    // 损坏的记录不会阻止找房页加载。
  }
  const { province, city, district } = link
  // 带筛选条件的分享链接即使没有地区，也不能混入接收者的上次定位。
  const hasLinkedRegion = explicitFilters || Boolean(province || city || district)
  const region = previous && !hasLinkedRegion ? previous : { province, city, district }
  // 即使地区全空，这条记录也表示已经进入过 Find。先占用首次机会，再开始异步定位。
  rememberFindRegion(region)
  return { region, autoLocate: !previous && !hasLinkedRegion }
}
