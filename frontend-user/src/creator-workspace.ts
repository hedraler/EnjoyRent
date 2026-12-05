import type { Post } from './journey'
import type { Page } from './types'
export interface CreatorStats {
  publishedCount: number
  normalCount: number
  promotionCount: number
  activeCooperations: number
  expiringCooperations: number
  pendingOffers: number
  settledNetFen: number
}
export interface CreatorContent {
  post: Post
  likeCount: number
  favoriteCount: number
  commentCount: number
}
export interface CreatorOverview {
  stats: CreatorStats
  posts: Page<CreatorContent>
}
