import type { Page } from './types'

export interface PublicAuthor {
  avatarFileId?: number | null
  userId: number
  displayName: string
  bio: string
  username?: string
}
export interface PropertySocial {
  owner: PublicAuthor
  likeCount: number
  favoriteCount: number
  commentCount: number
  liked: boolean
  favorited: boolean
}
export interface PropertyComment {
  id: number
  author: PublicAuthor
  body: string
  createdAt: string
  replyToCommentId?: number | null
  replyToUsername?: string | null
  likeCount?: number
  liked?: boolean
}
export const emptyComments = (): Page<PropertyComment> => ({ items: [], page: 1, size: 20, total: 0 })
