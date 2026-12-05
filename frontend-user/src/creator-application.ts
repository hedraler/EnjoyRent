export interface WrittenSample {
  title: string
  body: string
}

export interface SamplePost extends WrittenSample {
  id: number
  photoFileIds: number[]
  createdAt: string
}

export interface CreatorApplication {
  id: number
  displayName: string
  bio: string
  sampleType: 'DRAFT' | 'POST'
  postId: number | null
  sampleTitle: string
  sampleBody: string
  photoFileIds: number[]
  draftTitle: string
  draftBody: string
  agreeRules: boolean
  status: 'PENDING' | 'REJECTED' | 'APPROVED'
  reviewReason: string | null
}

export function sampleParagraphs(body: string) {
  return body
    .trim()
    .split(/\n\s*\n/u)
    .filter(Boolean)
}
