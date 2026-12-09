import type { PublicAuthor } from './property-post'
export interface UserHome {
  userId: number
  username: string
  displayName: string
  bio: string
  avatarFileId?: number | null
  membershipYears?: number
  followingCount: number
  followerCount: number
}
export interface HomePost {
  id: number
  author: PublicAuthor
  title: string
  body: string
  photoFileIds: number[]
  promotion: boolean
  status: string
  version: number
  likeCount: number
  liked: boolean
}
