import { expect, it, vi } from 'vitest'
import { chatSession } from './chat-workspace'
import { user } from './api'
import type { User } from './types'

vi.mock('./api', async () => {
  const { shallowRef } = await import('vue')
  return { user: shallowRef(null), request: vi.fn() }
})

it('草稿和待重试消息按账号与身份保存，退出后清理', () => {
  const account = { id: 42, username: 'chat-test', roles: ['TENANT', 'CREATOR', 'OWNER'] } as User
  user.value = account
  const personal = chatSession('PERSONAL')
  personal.drafts[5] = '看房草稿'
  personal.outgoing.push({
    requestId: 'original-request',
    conversationId: 5,
    body: '周末方便吗',
    status: 'unconfirmed',
    error: '等待重试',
  })
  expect(chatSession('CREATOR')).toBe(personal)
  const landlord = chatSession('OWNER')
  expect(landlord.drafts[5]).toBeUndefined()
  expect(landlord.outgoing).toHaveLength(0)
  landlord.drafts[5] = '房东工作台草稿'
  expect(chatSession('CREATOR').outgoing[0].requestId).toBe('original-request')
  expect(chatSession('PERSONAL').drafts[5]).toBe('看房草稿')
  user.value = null
  user.value = account
  expect(chatSession('OWNER').drafts[5]).toBeUndefined()
  expect(chatSession('CREATOR').outgoing).toHaveLength(0)
  user.value = { ...account, id: 77 }
  expect(chatSession('PERSONAL').drafts[5]).toBeUndefined()
})
