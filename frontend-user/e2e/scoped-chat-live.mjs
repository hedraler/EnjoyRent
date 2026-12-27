// Run by OrdersDesktopLiveIT with a fresh database and real authenticated HTTP and WebSocket endpoints.
import { expect, chromium } from '@playwright/test'
import { preview } from 'vite'
import { resolve } from 'node:path'
import { randomUUID } from 'node:crypto'

const target = 'http://127.0.0.1:' + Number(process.argv[2])
const lab = target === 'http://127.0.0.1:24200' ? await (await import('./lab-live.mjs')).supervised('scoped-chat') : null
const liveRequests = []
const f = JSON.parse(process.env.CHAT_FIXTURE)
async function api(user, scope, path, body, expected = 200) {
  const response = await fetch(target + path, {
    method: body === undefined ? 'GET' : 'POST',
    headers: {
      'Content-Type': 'application/json',
      'X-Chat-Workspace': scope,
      ...(user && { Authorization: 'Bearer ' + user.accessToken }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const envelope = await response.json()
  if (lab) liveRequests.push({path:path.split('?')[0],scope,expected,status:response.status,request:response.headers.get('x-request-id')})
  if (envelope.data?.refreshToken) lab?.sessions.add(envelope.data.refreshToken)
  expect(response.status, path + ' ' + scope + ' ' + envelope.message).toBe(expected)
  return envelope.data
}
const login = (account) =>
  api(null, 'PERSONAL', '/api/auth/login', {
    username: account.username,
    password: process.env.CHAT_PASSWORD,
  })
const [a, b, visitor] = await Promise.all([login(f.a), login(f.b), login(f.visitor)])
const chat = (id) => '/api/conversations/' + id
const contact = (who, scope, type, id, expected) =>
  api(who, scope, '/api/conversations', { contextType: type, contextId: id }, expected)
const history = (who, scope, id, extra = '') => api(who, scope, chat(id) + '/messages' + extra)
const unread = async (who, scope) => (await api(who, scope, '/api/me/unread-counts')).messages
const read = (who, scope, id, expected) =>
  api(who, scope, '/api/me/conversations/' + id + '/read', {}, expected)
const sharePath = '/api/posts/' + f.post + '/shares'
const note = (body) => ({ body, requestId: randomUUID() })
const send = (who, scope, id, input, expected) => api(who, scope, chat(id) + '/messages', input, expected)
const connections = []
async function connect(who, scope, denied = false) {
  const ws = new WebSocket(target.replace('http:', 'ws:') + '/ws/conversations')
  const frames = []
  connections.push(ws)
  ws.onmessage = (e) => frames.push(JSON.parse(e.data))
  const closed = new Promise((done) => ws.addEventListener('close', (e) => done(e.code), { once: true }))
  await new Promise((ok, fail) => {
    ws.onopen = ok
    ws.onerror = fail
  })
  ws.send(JSON.stringify({ type: 'AUTH', accessToken: who.accessToken, workspace: scope }))
  const wait = async (type, requestId) => {
    const get = () =>
      frames.find((r) => r.data?.type === type && (!requestId || r.data.requestId === requestId))
    await expect.poll(get, { timeout: 10000, message: type + ' ' + scope }).toBeTruthy()
    return get()
  }
  if (denied) {
    expect((await wait('ERROR')).code).toBe(40301)
    expect(await closed).toBe(4004)
  } else await wait('AUTHENTICATED')
  return { ws, frames, wait, closed }
}

let browser, server
try {
  // These arrive from both ends before this pair has a personal chat.
  const personal = await Promise.all([
    contact(a, 'TENANT', 'USER', f.b.id),
    contact(b, 'CREATOR', 'USER', f.a.id),
    contact(a, 'CREATOR', 'USER', f.b.id),
    contact(b, 'TENANT', 'USER', f.a.id),
  ])
  const pp = personal[0].id
  expect(new Set(personal.map((c) => c.id)).size).toBe(1)
  for (const ac of [a, b])
    for (const workspace of ['TENANT', 'CREATOR']) {
      const detail = await api(ac, workspace, chat(pp))
      for (const end of [detail.self, detail.other]) {
        expect(end).toMatchObject({ chatScope: 'PERSONAL', hasCreatorRole: true, hasOwnerRole: true })
      }
    }
  await contact(a, 'TENANT', 'USER', f.a.id, 400)
  const home = await contact(a, 'TENANT', 'PROPERTY', f.first.propertyId)
  const pb = home.id
  expect(pb).toBe(f.canonical)
  expect((await contact(a, 'CREATOR', 'PROPERTY', f.second.propertyId)).id).toBe(pb)
  const cooperation = await contact(b, 'OWNER', 'COOPERATION', f.cooperation)
  expect(cooperation.id).toBe(pb)
  expect(cooperation.contexts).toEqual(
    expect.arrayContaining([
      { type: 'PROPERTY', id: f.first.propertyId },
      { type: 'PROPERTY', id: f.second.propertyId },
      { type: 'COOPERATION', id: f.cooperation },
    ]),
  )
  expect((await contact(a, 'CREATOR', 'COOPERATION', f.cooperation)).id).toBe(pb)
  const op = (await contact(b, 'TENANT', 'PROPERTY', f.reverse.propertyId)).id
  expect(new Set([pp, pb, op]).size).toBe(3)
  expect((await contact(a, 'OWNER', 'USER', f.b.id)).id).toBe(op)
  expect((await contact(a, 'TENANT', 'POST', f.post)).id).toBe(pp)
  expect((await history(a, 'CREATOR', pb)).total).toBe(0)
  expect((await api(b, 'OWNER', chat(f.alias))).id).toBe(pb)
  await api(b, 'TENANT', chat(f.alias), undefined, 404)
  await api(visitor, 'OWNER', '/api/conversations', undefined, 403)
  await contact(visitor, 'TENANT', 'COOPERATION', f.cooperation, 404)
  await api(visitor, 'TENANT', chat(pb), undefined, 404)
  await api(a, 'OWNER', chat(pb) + '/messages', undefined, 404)
  await send(a, 'OWNER', pb, note('错误工作区'), 404)
  await read(a, 'OWNER', pb, 404)
  for (const [acct, ws, ids] of [
    [a, 'OWNER', [op]],
    [b, 'OWNER', [pb]],
    [a, 'CREATOR', [pp, pb]],
    [b, 'TENANT', [pp, op]],
  ]) {
    expect((await api(acct, ws, '/api/conversations')).items.map((c) => c.id).sort()).toEqual(ids.sort())
  }
  console.log(
    'HTTP scoped chats: personal=' +
      pp +
      ', A personal/B owner=' +
      pb +
      ', reversed=' +
      op +
      '; no message on entry; verified legacy link, four workspaces and rejected wrong scopes.',
  )

  const [aTenant, aCreator, aOwner, bTenant, bCreator, bOwner] = await Promise.all([
    connect(a, 'TENANT'),
    connect(a, 'CREATOR'),
    connect(a, 'OWNER'),
    connect(b, 'TENANT'),
    connect(b, 'CREATOR'),
    connect(b, 'OWNER'),
  ])
  await connect(visitor, 'OWNER', true)
  const greeting = note('你好，周末见')
  await send(a, 'CREATOR', pp, greeting)
  await Promise.all(
    [aTenant, aCreator, bTenant, bCreator].map((c) => c.wait('NEW_MESSAGE', greeting.requestId)),
  )
  expect(await unread(b, 'TENANT')).toBe(1)
  expect(await unread(b, 'CREATOR')).toBe(1)
  expect(await unread(b, 'OWNER')).toBe(0)
  await read(b, 'CREATOR', pp)
  await Promise.all([bTenant.wait('CONVERSATION_READ'), bCreator.wait('CONVERSATION_READ')])
  expect(await unread(b, 'TENANT')).toBe(0)
  expect((await history(b, 'CREATOR', pp)).items[0].context ?? null).toBe(null)
  const question = note('第一套房的采光怎么样')
  const command = { type: 'SEND_MESSAGE', conversationId: pb, ...question }
  aCreator.ws.send(JSON.stringify(command))
  const ack = await aCreator.wait('MESSAGE_ACK', question.requestId)
  expect(ack.data.message.context ?? null).toBeNull()
  await Promise.all([aTenant, bOwner].map((c) => c.wait('NEW_MESSAGE', question.requestId)))
  await send(a, 'TENANT', f.alias, question)
  expect((await history(b, 'OWNER', f.alias)).total).toBe(1)
  await send(a, 'TENANT', pb, { ...question, body: '改成另一段正文' }, 409)
  await send(a, 'TENANT', pb, note('第二套也想看'))
  // A client from the previous draft may still send a context. The server preserves only the text.
  await send(b, 'OWNER', pb, {
    ...note('合作推广的安排'),
    context: { type: 'COOPERATION', id: f.cooperation },
  })
  const secondPage = await history(a, 'CREATOR', pb, '?page=2&size=1')
  expect(secondPage.items[0].body).toBe('第二套也想看')
  expect(secondPage.items[0].context ?? null).toBeNull()
  const other = note('咨询反方向的房源')
  await send(b, 'TENANT', op, other)
  await Promise.all([aOwner, bCreator, bTenant].map((c) => c.wait('NEW_MESSAGE', other.requestId)))
  // PONG after the positive delivery provides an additional live connection check for each excluded client.
  for (const c of [aTenant, aCreator, aOwner, bTenant, bCreator, bOwner])
    c.ws.send(JSON.stringify({ type: 'PING' }))
  await Promise.all([aTenant, aCreator, aOwner, bTenant, bCreator, bOwner].map((c) => c.wait('PONG')))
  for (const [excluded, id] of [
    [aOwner, greeting.requestId],
    [bOwner, greeting.requestId],
    [aOwner, question.requestId],
    [bCreator, question.requestId],
    [bTenant, question.requestId],
    [aTenant, other.requestId],
    [aCreator, other.requestId],
    [bOwner, other.requestId],
  ]) {
    expect(excluded.frames.some((r) => r.data?.requestId === id)).toBe(false)
  }
  expect(aOwner.frames.some((r) => r.data?.type === 'CONVERSATION_READ')).toBe(false)
  aOwner.ws.send(JSON.stringify(command))
  expect((await aOwner.wait('ERROR', question.requestId)).code).toBe(40401)
  expect(await unread(a, 'OWNER')).toBe(1)
  expect(await unread(b, 'OWNER')).toBe(1)
  await read(a, 'CREATOR', pb)
  expect(await unread(a, 'OWNER')).toBe(1)
  aCreator.ws.close()
  await aCreator.closed
  const reconnected = await connect(a, 'CREATOR')
  reconnected.ws.send(JSON.stringify(command))
  expect((await reconnected.wait('MESSAGE_ACK', question.requestId)).data.message.id).toBe(
    ack.data.message.id,
  )
  expect((await history(a, 'CREATOR', pb)).total).toBe(3)
  const recipients = await api(a, 'TENANT', '/api/me/share-recipients')
  expect(recipients.items.map((r) => [r.userId, r.chatScope, r.conversationId])).toEqual(
    expect.arrayContaining([
      [f.b.id, 'PERSONAL', pp],
      [f.b.id, 'OWNER', pb],
    ]),
  )
  expect(recipients.total).toBe(2)
  const batch = {
    conversationIds: [pb, pp],
    requestId: randomUUID(),
    note: '同时分享给两个身份',
  }
  const results = await Promise.all([
    api(a, 'CREATOR', sharePath, batch),
    api(a, 'TENANT', sharePath, { ...batch, conversationIds: [pp, pb, pp] }),
  ])
  expect(results[1]).toEqual(results[0])
  const delivered = results[0].recipients
  expect(new Set(delivered.flatMap((t) => [t.postMessageId, t.noteMessageId])).size).toBe(4)
  await api(a, 'OWNER', sharePath, batch, 404)
  await api(a, 'TENANT', sharePath, { ...batch, conversationIds: [pp] }, 409)
  for (const r of delivered) {
    const data = await history(b, r.conversationId === pb ? 'OWNER' : 'TENANT', r.conversationId)
    expect(data.items.find((m) => m.id === r.postMessageId)).toMatchObject({
      kind: 'POST_SHARE',
      sharedPost: { postId: f.post },
    })
    expect(data.items.find((m) => m.id === r.noteMessageId).body).toBe(batch.note)
    expect(data.items.find((m) => m.id === r.postMessageId).context ?? null).toBeNull()
    expect(data.items.find((m) => m.id === r.noteMessageId).context ?? null).toBeNull()
  }
  console.log(
    'WebSocket: six concurrent workspace connections, scoped pushes and read sync, reconnect and HTTP/WS retry; two conversation targets, four unique share messages.',
  )
  connections.forEach((c) => c.close())

  if (!lab) server = await preview({
    root: resolve('frontend-user'),
    configFile: false,
    preview: { host: '127.0.0.1', port: 0, proxy: { '/api': target, '/ws': { target, ws: true } } },
  })
  const base = lab?.base ?? 'http://127.0.0.1:' + server.httpServer.address().port
  browser = await chromium.launch({ channel: process.platform === 'win32' ? 'msedge' : undefined })
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 960 } })
  await ctx.addInitScript((tokens) => {
    if (!localStorage.getItem('enjoy-rent.tokens'))
      localStorage.setItem('enjoy-rent.tokens', JSON.stringify(tokens))
  }, a)
  const page = await ctx.newPage()
  const errors = []
  const httpErrors = []
  function checkPage(view, account) {
    lab?.observe(view)
    view.on('pageerror', (error) => errors.push(error.message))
    view.on('response', (response) => {
      if (response.status() < 400) return
      const request = response.request()
      httpErrors.push({
        account,
        method: request.method(),
        path: new URL(response.url()).pathname,
        workspace: request.headers()['x-chat-workspace'],
        status: response.status(),
      })
    })
  }
  checkPage(page, 'a')
  const sentFrames = []
  page.on('websocket', (socket) =>
    socket.on('framesent', ({ payload }) => {
      const frame = JSON.parse(String(payload))
      if (frame.type === 'SEND_MESSAGE') sentFrames.push(frame)
    }),
  )
  const unitPosts = '/api/properties/' + f.second.propertyId + '/units/' + f.second.unitId + '/posts'
  const [related] = await Promise.all([
    page.waitForResponse((r) => new URL(r.url()).pathname === unitPosts && r.request().method() === 'GET'),
    page.goto(base + '/homes/' + f.second.propertyId + '?unitId=' + f.second.unitId),
  ])
  expect(related.status(), unitPosts).toBe(200)
  expect(await related.json()).toMatchObject({ code: 0, data: { items: expect.any(Array) } })
  await expect(page.locator('.unit-posts [role=alert]')).toHaveCount(0)
  await page.getByRole('button', { name: '咨询房东' }).click()
  await expect(page).toHaveURL(/\/messages\?conversation=/)
  await expect(page.locator('.messages-connection')).toHaveText('已连接')
  expect(new URL(page.url()).searchParams.get('conversation')).toBe(String(pb))
  const draft = page.getByRole('textbox', { name: '文字留言' })
  await expect(page.getByLabel('关联对象')).toHaveCount(0)
  expect([...new URL(page.url()).searchParams.keys()]).toEqual(['conversation'])
  await draft.fill('浏览器咨询第二套房')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.messages-bubble').filter({ hasText: '浏览器咨询第二套房' })).toBeVisible()
  expect(sentFrames.at(-1)).toEqual({
    type: 'SEND_MESSAGE',
    conversationId: pb,
    requestId: expect.any(String),
    body: '浏览器咨询第二套房',
  })
  await expect.poll(async () => {
    const latest = (await history(b, 'OWNER', pb)).items[0]
    return {body:latest.body, context:latest.context ?? null}
  }).toEqual({body:'浏览器咨询第二套房', context:null})
  await page.screenshot({ ...lab?.shield(page), path: resolve(lab?.out ?? resolve('.local/it-browser'), 'scoped-chat-live.png'), animations: 'disabled' })
  await draft.fill('保留这套房的草稿')
  await page.getByRole('link', { name: '查看对方主页' }).click()
  await page.getByRole('button', { name: '私信联系' }).click()
  await expect(draft).toHaveValue('')
  expect(new URL(page.url()).searchParams.get('conversation')).toBe(String(pp))
  await page.goBack()
  await page.goBack()
  await expect(draft).toHaveValue('保留这套房的草稿')
  await page.goto(base + '/creator/messages?conversation=' + pb)
  await expect(page.locator('.messages-bubble').filter({ hasText: '浏览器咨询第二套房' })).toBeVisible()
  await page.goto(base + '/owner/messages?conversation=' + pb)
  await expect(page.locator('.messages-welcome [role=alert]')).toBeVisible()
  await expect(draft).toHaveCount(0)
  // Only this deliberate cross-workspace link may fail, once and on the correct account.
  const wrongWorkspace = { account: 'a', method: 'GET', path: chat(pb), workspace: 'OWNER', status: 404 }
  expect(httpErrors).toEqual([wrongWorkspace])
  await page.goto(base + '/owner/messages?conversation=' + op)
  await expect(page.locator('.messages-bubble').filter({ hasText: other.body })).toBeVisible()
  await expect(draft).toHaveValue('')
  await page.reload()
  await expect(page.locator('.messages-heading-copy small')).toHaveText('个人')
  await page.goto(base + '/creator/cooperations')
  await page.getByRole('button', { name: '查看报价' }).click()
  await page.getByRole('button', { name: '联系房东', exact: true }).click()
  await expect(page).toHaveURL(
    (url) => url.pathname === '/creator/messages' && url.searchParams.get('conversation') === String(pb),
  )
  await expect(draft).toBeVisible()
  await expect(page.getByLabel('关联对象')).toHaveCount(0)

  const landlord = await browser.newContext({ viewport: { width: 1440, height: 960 } })
  await landlord.addInitScript(
    (tokens) => localStorage.setItem('enjoy-rent.tokens', JSON.stringify(tokens)),
    b,
  )
  const ownerPage = await landlord.newPage()
  checkPage(ownerPage, 'b')
  await ownerPage.goto(base + '/owner/cooperations?id=' + f.cooperation)
  await ownerPage.getByRole('button', { name: '联系创作者', exact: true }).click()
  await expect(ownerPage).toHaveURL(
    (url) => url.pathname === '/owner/messages' && url.searchParams.get('conversation') === String(pb),
  )
  await expect(ownerPage.getByRole('textbox', { name: '文字留言' })).toBeVisible()
  await expect(ownerPage.getByLabel('关联对象')).toHaveCount(0)

  await page.goto(base + '/posts/' + f.post)
  await page.getByRole('button', { name: '分享帖子' }).click()
  await page.getByRole('button', { name: '查看更多分享用户' }).click()
  const picker = page.getByRole('dialog', { name: '选择分享用户' })
  await picker.getByRole('checkbox', { name: '选择' + f.b.username + ' · 房东', exact: true }).check()
  await expect(
    picker.getByRole('checkbox', { name: '选择' + f.b.username + ' · 个人', exact: true }),
  ).not.toBeChecked()
  console.log(
    'Live UI: creator and landlord cooperation buttons opened the same conversation, and share picker distinguished both identities of the same peer.',
  )
  expect(errors).toEqual([])
  expect(httpErrors).toEqual([wrongWorkspace])
  console.log('Browser HTTP: unit posts loaded, one intentional wrong-workspace 404, no other errors.')
  console.log(
    'Edge 1440x960: consulted from an actual home, sent plain text without a business object, switched to personal profile chat, restored draft, checked creator/owner deep links and reloaded reverse chat.',
  )
} finally {
  for (const ws of connections) if (ws.readyState < WebSocket.CLOSING) ws.close()
  if (browser) await browser.close()
  if (server) await server.close()
  if (lab) {
    const { writeFile } = await import('node:fs/promises')
    await writeFile(resolve(lab.out,'protocol.json'), JSON.stringify({requests:liveRequests,sockets:connections.length},null,2))
    await lab.finish()
  }
}
