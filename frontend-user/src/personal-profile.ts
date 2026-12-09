export interface MyProfile {
  userId: number
  username: string
  displayName: string
  bio: string
  avatarFileId: number | null
  email: string | null
  contact: string | null
  joinedOn: string
  membershipYears: number
}

export const membershipLabel = (years: number) => (years > 0 ? `${years} 年用户` : '加入未满 1 年')
export const joinedMonth = (date: string) => {
  const [year, month] = date.split('-')
  return `${year} 年 ${Number(month)} 月`
}
