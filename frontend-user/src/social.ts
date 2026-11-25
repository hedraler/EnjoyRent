import type { PublicAuthor } from './property-post'

export interface FollowState {
  following: boolean
  followsMe: boolean
}
export type ActivityCategory = 'comments' | 'reactions' | 'follows'
export interface ActivityNotice {
  id: number
  kind: 'COMMENT' | 'LIKE' | 'FAVORITE' | 'FOLLOW'
  actor: PublicAuthor
  createdAt: string
  readAt: string | null
  propertyId: number | null
  propertyTitle: string | null
  photoFileId: number | null
  propertyAvailable: boolean
  commentId: number | null
  body: string | null
  commentDeleted: boolean
  reply: boolean
  relationship: FollowState
}

/** 从两个独立方向的当前关系推导按钮文案。 */
export function followLabel(state: FollowState) {
  if (state.following) return state.followsMe ? '互相关注' : '已关注'
  return state.followsMe ? '回关' : '关注'
}
