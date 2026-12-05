export interface ShareRecipient {
  userId: number
  username: string
  displayName: string
  chatScope: 'PERSONAL' | 'OWNER'
  conversationId: number
  lastMessageAt: string
}
export interface SharedPost {
  postId: number
  available: boolean
  title: string | null
  body: string | null
  photoFileId: number | null
  authorUserId: number | null
  authorUsername: string | null
}
export interface PostSocial {
  likeCount: number
  favoriteCount: number
  commentCount: number
  liked: boolean
  favorited: boolean
}
