export interface WalletSummary {
  accountId: number | null
  currency: string
  availableFen: number
  frozenFen: number
  version: number
}
export interface WalletEntry {
  bucket: 'AVAILABLE' | 'FROZEN'
  deltaFen: number
  balanceAfter: number
}
export interface WalletTransaction {
  id: number
  kind: 'SIMULATED_TOP_UP' | 'RESERVE' | 'RELEASE' | 'REWARD_NET' | 'REWARD_FEE' | 'REVERSAL'
  businessType: string
  businessKey: string
  amountFen: number
  availableAfter: number
  frozenAfter: number
  note: string
  createdAt: string
  entries: WalletEntry[]
}
export interface WalletReservation {
  id: number
  purpose: 'ARRIVAL_REWARD' | 'DEAL_REWARD'
  businessKey: string
  amountFen: number
  status: 'RESERVED' | 'RELEASED' | 'SETTLED'
  reserveTransactionId: number
  releaseTransactionId: number | null
  createdAt: string
  releasedAt: string | null
}
export interface TopUpOptions {
  enabled: boolean
  packages: { code: string; label: string; amountFen: number }[]
}
export interface PendingTopUp {
  packageCode: string
  requestId: string
}
export interface WalletReconciliation {
  userId: number
  account: WalletSummary
  ledgerAvailableFen: number
  ledgerFrozenFen: number
  reservedFen: number
  unbalancedTransactions: number
  mismatchedAccounts: number
  globalAccountNetFen: number
  consistent: boolean
}
export const walletKind: Record<string, string> = {
  SIMULATED_TOP_UP: '模拟充值',
  RESERVE: '业务预留',
  RELEASE: '预留释放',
  REWARD_NET: '创作者奖励结算',
  REWARD_FEE: '逐笔平台服务费',
  REVERSAL: '人工核查冲正',
}
export const purposeName: Record<string, string> = { ARRIVAL_REWARD: '到场奖励', DEAL_REWARD: '成交奖励' }

/** 按账号保存不含凭证的待确认充值，刷新页面后仍使用同一个操作UUID。 */
export const pendingKey = (userId: number) => `enjoy-rent.wallet-topup.${userId}`
export function readPending(userId: number): PendingTopUp | null {
  try {
    const raw = localStorage.getItem(pendingKey(userId))
    const item = raw ? JSON.parse(raw) : null
    return item &&
      ['SMALL', 'MEDIUM', 'LARGE'].includes(item.packageCode) &&
      typeof item.requestId === 'string' &&
      /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(item.requestId)
      ? item
      : null
  } catch {
    return null
  }
}
export function savePending(userId: number, request: PendingTopUp) {
  try {
    localStorage.setItem(pendingKey(userId), JSON.stringify(request))
  } catch {
    throw new Error('无法保存本次充值标识，请允许本地存储后重试')
  }
}
/** 使用跨标签页锁创建或复用待确认请求，先持久化UUID再允许发送资金操作。 */
export async function beginTopUp(
  userId: number,
  packageCode: string,
  isCurrent?: () => boolean,
): Promise<PendingTopUp> {
  if (!Number.isSafeInteger(userId) || userId <= 0 || !['SMALL', 'MEDIUM', 'LARGE'].includes(packageCode))
    throw new Error('充值操作不合法')
  if (typeof navigator === 'undefined' || !navigator.locks)
    throw new Error('当前浏览器不支持安全充值操作，请使用支持Web Locks的浏览器')
  return navigator.locks.request(`enjoy-rent-wallet-topup-${userId}`, () => {
    if (isCurrent && !isCurrent()) throw new Error('登录状态已变化，请重新核对账户')
    const prior = readPending(userId)
    if (prior) return prior
    const operation = { packageCode, requestId: crypto.randomUUID() }
    savePending(userId, operation)
    return operation
  })
}
export function clearPending(userId: number, requestId: string) {
  if (readPending(userId)?.requestId === requestId) localStorage.removeItem(pendingKey(userId))
}
