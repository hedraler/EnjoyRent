import { useCascaderAreaData } from '@vant/area-data'
import type { Region } from './location'

export const provinces = useCascaderAreaData()

export function matchRegion(region: Region) {
  const province = provinces.find((item) => item.text === region.province)
  const city = province?.children?.find((item) => item.text === region.city)
  const district = city?.children?.find((item) => item.text === region.district)
  return { province, city, district }
}
