import type { FacilityUse } from './types'

export const unitPath = (propertyId: number, unitId: number) => `/homes/${propertyId}?unitId=${unitId}`

export const sharedFacilities = [
  { key: 'toilet', name: '卫生间' },
  { key: 'shower', name: '浴室' },
  { key: 'washer', name: '洗衣机' },
] as const

export const facilityLabels: Record<FacilityUse, string> = {
  PRIVATE: '独用',
  SHARED: '共用',
  NONE: '未配备',
}
