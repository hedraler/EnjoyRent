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
