import { post, request } from './api'
import { ref } from 'vue'
export interface Region {
  province: string
  city: string
  district: string
}
export const locationDisabled = ref(false)
export async function checkLocation() {
  const status = await request<{ enabled: boolean }>('/api/discovery/location/status', {}, false)
  if (typeof status?.enabled !== 'boolean') throw new Error('暂时无法检测定位服务，请稍后再试。')
  locationDisabled.value = !status.enabled
  return status.enabled
}
export async function currentRegion(): Promise<Region & { accuracy: number }> {
  if (!(await checkLocation())) throw new Error('自动定位尚未配置，请手动选择省市区。')
  if (!window.isSecureContext || !navigator.geolocation)
    throw new Error('当前环境不支持定位，请使用 HTTPS 或手动选择省市区。')
  const position = await new Promise<GeolocationPosition>((resolve, reject) => {
    navigator.geolocation.getCurrentPosition(
      resolve,
      (error) =>
        reject(
          new Error(
            error.code === 1
              ? '定位权限未开启，请手动选择省市区。'
              : error.code === 3
                ? '定位超时，请重试或手动选择省市区。'
                : '暂时无法获取位置，请手动选择省市区。',
          ),
        ),
      { enableHighAccuracy: false, timeout: 8000, maximumAge: 300000 },
    )
  })
  const region = await post<Region>(
    '/api/discovery/location',
    {
      latitude: position.coords.latitude,
      longitude: position.coords.longitude,
    },
    false,
  )
  return { ...region, accuracy: position.coords.accuracy }
}
