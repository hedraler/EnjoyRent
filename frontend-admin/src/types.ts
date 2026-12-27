export interface User {
  id: number
  username: string
  roles: string[]
}
export interface Tokens {
  accessToken: string
  refreshToken: string
  tokenType: string
  expiresIn: number
  user: User
}
export interface Page<T> {
  items: T[]
  page: number
  size: number
  total: number
}
export interface ReviewEvent {
  id: number
  revisionNumber: number
  decision: string
  reason: string
  createdAt: string
}
export interface HousingApplication {
  reviewBlocked?: boolean
  id: number
  applicantUserId: number
  identityApplicationId: number | null
  legalName: string
  certificateFileIds: number[]
  certificateNumber: string
  propertyLocation: string
  status: string
  reviewReason: string | null
  createdAt: string
  reviewedAt: string | null
  rentalPropertyId: number | null
}
export interface OwnerApplication {
  firstHousing: HousingApplication | null
  id: number
  applicantUserId: number
  legalName: string
  identityFileIds: number[]
  status: string
  reviewReason: string | null
  createdAt: string
  history: ReviewEvent[]
}
export interface CreatorApplication {
  id: number
  applicantUserId: number
  username: string
  displayName: string
  bio: string | null
  sampleType: 'DRAFT' | 'POST'
  postId: number | null
  sampleTitle: string | null
  sampleBody: string
  photoFileIds: number[]
  agreeRules: boolean
  rulesVersion: string
  status: 'PENDING' | 'APPROVED' | 'REJECTED'
  reviewReason: string | null
  createdAt: string
  reviewedAt: string | null
}
export interface FileInfo {
  id: number
  contentUrl: string
  originalFilename: string
  purpose: string
  visibility: string
  status: string
}
export interface Unit {
  details?: { attributes?: import('../../frontend-shared/rental-attributes').RentalAttributes | null } | null
  id?: number
  code: string
  name: string
  area: number
  monthlyRentFen: number
}
export interface PropertyContent {
  rentalMode: 'WHOLE' | 'ROOM'
  title: string
  city: string
  district: string
  community: string
  address: string
  description: string
  ownershipFileId: number | null
  photoFileIds: number[]
  units: Unit[]
}
export interface Property extends Omit<PropertyContent, 'address'> {
  reviewBlocked?: boolean
  updatedAt?: string
  address: string | null
  id: number
  version: number
  revisionNumber: number
  status: string
  published: boolean
  history: ReviewEvent[]
}
export interface Revision {
  revisionNumber: number
  snapshot: { input: PropertyContent; units: Unit[] }
  createdAt: string
}
export const statusName: Record<string, string> = {
  DRAFT: '草稿',
  PENDING: '审核中',
  APPROVED: '已通过',
  REJECTED: '未通过',
}
export const money = (fen: number) =>
  new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 }).format(fen / 100)
export const localTime = (value: string) =>
  new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(new Date(value))
