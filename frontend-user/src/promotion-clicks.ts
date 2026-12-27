import { shallowReactive, watch } from 'vue'
import { loginVersion, post, privateTabOwner, storedTokens, user } from './api'

type Click = { postId: number; unitId: number; clickId: string }
type Receipt = Click & { pending?: Promise<void> }
const outstanding = shallowReactive(new Map<number, Receipt>())
const key = 'enjoy-rent.pending-promotion-clicks'

// 仅保存未确认的点击编号，刷新后由用户决定是否重试。绝不写入凭证或房源内容。
function persist() {
  try {
    const owner = privateTabOwner()
    if (!owner || !outstanding.size) sessionStorage.removeItem(key)
    else sessionStorage.setItem(key, JSON.stringify({
      owner,
      clicks: [...outstanding.values()].map(({ postId, unitId, clickId }) => ({ postId, unitId, clickId })),
    }))
  } catch { /* 浏览器禁用存储时仍保留当页的确认状态 */ }
}
try {
  const saved = JSON.parse(sessionStorage.getItem(key) || 'null')
  const owner = privateTabOwner()
  if (owner && saved?.owner === owner && Array.isArray(saved.clicks)) {
    for (const item of saved.clicks) {
      if (Number.isSafeInteger(item?.unitId) && item.unitId > 0 && Number.isSafeInteger(item.postId) &&
          item.postId > 0 && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(item.clickId))
        outstanding.set(item.unitId, { unitId: item.unitId, postId: item.postId, clickId: item.clickId })
    }
  }
} catch { /* 忽略损坏或不可访问的会话存储 */ }
persist()
watch(loginVersion, () => {
  outstanding.clear()
  persist()
}, { flush: 'sync' })

export function unconfirmedClick(unitId: number) {
  return outstanding.get(unitId)
}

function send(click: Click) {
  const { postId, clickId, unitId } = click
  const previous = outstanding.get(unitId)
  if (previous?.pending && previous.postId === postId) return
  const receipt: Receipt = { postId, unitId, clickId }
  const owner = user.value?.id
  const active = () => outstanding.get(unitId) === receipt && owner && owner === user.value?.id
  outstanding.set(unitId, receipt)
  persist()
  receipt.pending = (async () => {
    // 同一出租单元按用户点击顺序写入，避免早先点击晚到覆盖更新的来源。
    if (previous?.pending) await previous.pending
    if (!active()) return
    try {
      const result = await post<{ recorded: boolean }>('/api/posts/' + postId + '/touch', { clickId })
      // 只有业务端明确确认已记录或不适用才能预约。网关错误不能当作失效卡片。
      if (typeof result?.recorded !== 'boolean') throw new Error('未收到来源回执')
    } catch {
      if (active()) outstanding.set(unitId, { postId, unitId, clickId })
      return
    }
    if (active()) {
      outstanding.delete(unitId)
      persist()
    }
  })()
}

export function recordClick(postId: number, unitId: number) {
  if (!user.value) return
  const prior = outstanding.get(unitId)
  send(prior?.postId === postId ? prior : { postId, unitId, clickId: crypto.randomUUID() })
}

export function retryClick(unitId: number) {
  const receipt = outstanding.get(unitId)
  if (receipt && !receipt.pending) send(receipt)
}

/** 从订单页直接发起预约时，也必须等待同一账号、同一单元的来源确认。 */
export async function ensureClick(unitId: number) {
  const owner = user.value?.id
  const start = loginVersion.value
  const receipt = outstanding.get(unitId)
  if (!receipt) return
  if (!receipt.pending) retryClick(unitId)
  await outstanding.get(unitId)?.pending
  if (!owner || loginVersion.value !== start || owner !== user.value?.id || owner !== storedTokens()?.user.id)
    throw new Error('登录状态已变化，请返回房源重新确认。')
  if (outstanding.has(unitId)) throw new Error('推广来源尚未确认，请稍后重试预约。')
}
