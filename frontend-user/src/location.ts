import { post, request } from './api'
export interface Region {
  province: string
  city: string
  district: string
}
export async function currentRegion(): Promise<Region & { accuracy: number }> {
  const status = await request<{ enabled: boolean }>('/api/discovery/location/status', {}, false)
  if (!status.enabled) throw new Error('自动定位尚未配置，请手动填写省市区。')
  if (!window.isSecureContext || !navigator.geolocation)
    throw new Error('当前环境不支持定位，请使用 HTTPS 或手动填写省市区。')
  const position = await new Promise<GeolocationPosition>((resolve, reject) => {
    navigator.geolocation.getCurrentPosition(
      resolve,
      (error) =>
        reject(
          new Error(
            error.code === 1
              ? '定位权限未开启，请手动填写省市区。'
              : error.code === 3
                ? '定位超时，请重试或手动填写省市区。'
                : '暂时无法获取位置，请手动填写省市区。',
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
