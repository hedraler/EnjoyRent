import { expect, test, type Page } from '@playwright/test'

import { mockConversationSocket } from './conversation-fixture'

const envelope = (data: unknown) => ({ code: 0, message: '', data })
const forbiddenControls = '[role="search"],input[type="search"],input[placeholder*="搜索"],input[aria-label*="查找"]'
const paged = (items: unknown[], page: number, size: number, total: number) => ({ items, page, size, total })
const post = { id: 1, title: '地铁通勤日记', body: '窗外的风景', authorUserId: 1, authorUsername: '邻居',
  status: 'PUBLIC', photoFileIds: [], createdAt: '2025-01-01T12:00:00Z', promotion: false }

async function account(page: Page, roles = ['TENANT', 'OWNER']) {
  const user = { id: 42, username: '租住小记', roles }
  await page.addInitScript(user => localStorage.setItem('enjoy-rent.tokens',
    JSON.stringify({ accessToken: 'fixture-access', refreshToken: 'fixture-refresh', user })), user)
  await mockConversationSocket(page, user.id)
  const calls: URL[] = []
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url()), path = url.pathname
    calls.push(url)
    const n = Number(url.searchParams.get('page') || 1), size = Number(url.searchParams.get('size') || 12)
    const row = { id: n, name: '候选' + n, description: '当前账号', activityAt: null }
    let data: unknown = paged([], n, size, 0)
    if (path === '/api/me') data = user
    else if (path === '/api/profile') data = { displayName: '租住小记', bio: '' }
    else if (path === '/api/me/creator-enrollment') data = null
    else if (path === '/api/bookings/calendar') data = []
    else if (path === '/api/wallet/top-up-options') data = { enabled: false, packages: [] }
    else if (path.endsWith('/creator-enrollment/posts')) data = paged([{...post, id: n, title: '本人的样稿' + n}], n, size, 11)
    else if (path === '/api/properties') data = paged([{id:n,title:'房源'+n,community:'房源'+n,units:[{ id:n, name:'单元'+n }]}], n, size, 13)
    else if (path.endsWith('/availability')) data = [{unitId:2,status:'AVAILABLE'}]
    else if (path.endsWith('-options')) data = {...paged([row],n,size,5),scopeTotal:5,snapshotToken:'same-snapshot'}
    else if (path.endsWith('/unread-counts')) data = { notifications:0,messages:0 }
    else if (path.endsWith('/notices')) data = {items:[], total:0, unread:0}
    else if (path.endsWith('/location/status')) data = {enabled:false}
    return route.fulfill({json:envelope(data)})
  })
  return calls
}

for (const width of [1440, 390]) {
  test(`首页提交、翻页重试、清除、推荐与找房入口 ${width}px`, async ({page},info) => {
    await page.setViewportSize({ width, height: 900 })
    const seen: string[] = []
    const titles = ['地铁通勤日记', '地铁周记', '地铁游记', '搬家后的通勤时间', '地铁末班车',
      '从地铁站走回家', '周五的通勤路线', '两站地铁之外', '晚高峰通勤', '换乘地铁的小发现',
      '通勤路上的花园', '周末地铁出行', '新的通勤起点']
    const examples = titles.map((title, i) => ({ ...post, id:i+1, title, city:'杭州', district:'西湖区',
      body: i === 1 ? '从家里步行到车站，今天的通勤花了半小时。' : '记录沿途的街巷和回家的路。' }))
    let fail = true
    await page.route('**/api/**', route => {
      const u = new URL(route.request().url())
      if (u.pathname === '/api/coupon-campaigns') return route.fulfill({
        json: envelope({ ...paged([], 1, 3, 0), serverTime: new Date().toISOString(), claims: {} }),
      })
      if (u.pathname !== '/api/posts') return route.fulfill({json:envelope({enabled:false,items:[],total:0})})
      const q = u.searchParams.get('q'), n = Number(u.searchParams.get('page'))
      expect(u.searchParams.get('size')).toBe('12')
      seen.push(q + '/' + n)
      if (q === '地铁 通勤' && n === 2 && fail) {
        fail=false
        return route.fulfill({status:503,json:{code:50301,message:'暂时不可用',data:null}})
      }
      if (q === '!!!') return route.fulfill({status:400,json:{code:40001,message:'请输入关键词',data:null}})
      return route.fulfill({json:envelope(q === '地铁 通勤' ? paged(examples.slice((n-1)*12,n*12),n,12,examples.length) : paged([],n,12,0))})
    })
    await page.goto('/')
    const input = page.getByRole('searchbox', {name:'帖子关键词'})
    await expect(page.getByRole('heading',{name:'还没有公开分享'})).toBeVisible()
    await expect(page.getByRole('alert')).toHaveCount(0)
    await input.fill('地铁 通勤')
    await input.press('Enter')
    await expect(page.getByRole('heading',{name:'“地铁 通勤”的搜索结果'})).toBeVisible()
    await expect(page.getByRole('status')).toContainText('共 13 篇')
    const cards = page.locator('.feed-search-results .post-tile')
    await expect(cards).toHaveCount(12)
    const [first, second] = await cards.evaluateAll(els => els.slice(0,2).map(el => {
      const { x, y } = el.getBoundingClientRect()
      return {x,y}
    }))
    if (width === 390) expect(second!.y).toBeGreaterThan(first!.y)
    else {
      expect(second!.y).toBe(first!.y)
      expect(second!.x).toBeGreaterThan(first!.x)
    }
    await page.screenshot({path:info.outputPath('home.png')})
    await input.fill('尚未提交')
    await page.getByRole('button',{name:'下一页'}).click()
    await expect(page.getByRole('alert')).toContainText('暂时不可用')
    await page.getByRole('button',{name:'重新加载帖子'}).click()
    await expect(page.locator('.pagination')).toContainText('第 2 页')
    expect(seen.slice(-2)).toEqual(['地铁 通勤/2','地铁 通勤/2'])
    await page.getByRole('button',{name:'推荐',exact:true}).click()
    await expect(input).toHaveValue('')
    await expect(page.getByRole('heading',{name:'还没有公开分享'})).toBeVisible()
    await input.fill('X'.repeat(100))
    await input.press('Enter')
    await expect(page.getByRole('heading',{name:'没有找到相关帖子'})).toBeVisible()
    await expect(page.getByRole('status')).toContainText('共 0 篇')
    expect(await page.locator('.discovery-content').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
    await input.fill('!!!')
    await input.press('Enter')
    await expect(page.getByRole('alert')).toContainText('请输入关键词')
    await page.getByRole('button',{name:'清除关键词'}).click()
    await expect(page.getByRole('heading',{name:'还没有公开分享'})).toBeVisible()
    expect(seen.at(-1)).toBe('/1')
    await page.getByRole('link',{name:'去找房'}).click()
    await expect(page).toHaveURL('/find')
    await expect(page.locator(forbiddenControls)).toHaveCount(0)
    await page.getByRole('button',{name:'选择月租范围'}).click()
    await page.getByLabel('最低月租（元）').fill('3000')
    await page.getByRole('button',{name:'应用筛选'}).click()
    await expect(page.getByRole('button',{name:'选择月租范围'})).toContainText('3,000')
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  })

  test(`预约、本人样稿和房东筛选通过授权列表翻页选择 ${width}px`, async ({page}) => {
    await page.setViewportSize({width,height:900})
    const calls = await account(page)
    await page.goto('/orders?new=1&q=旧词')
    const booking = page.locator('.ob-unit-picker')
    await expect(booking.getByRole('combobox')).toBeEnabled()
    await expect(page.locator(forbiddenControls)).toHaveCount(0)
    await booking.getByRole('button',{name:'下一页'}).click()
    await booking.getByRole('combobox').selectOption('2')
    await expect.poll(() => calls.some(u => u.pathname === '/api/properties/2/availability')).toBe(true)
    await expect(page.getByRole('button',{name:'提交预约'})).toBeEnabled()
    await expect(page.locator('.ob-alert')).toHaveCount(0)

    await page.goto('/creator-application?keyword=旧词')
    await page.getByRole('button',{name:'选择我的普通帖'}).click()
    const picker = page.getByRole('dialog')
    await expect(page.locator(forbiddenControls)).toHaveCount(0)
    await picker.getByRole('button',{name:'下一页'}).click()
    await picker.getByRole('radio',{name:'本人的样稿2'}).check()
    await picker.getByRole('button',{name:'使用这篇帖子'}).click()
    await expect(page.getByRole('heading',{name:'本人的样稿2'})).toBeVisible()

    await page.goto('/owner/bookings?tab=intents&keyword=旧词')
    const register=page.getByRole('complementary',{name:'意向记录'})
    for(const kind of ['房源','租客']) {
      await register.getByRole('button',{name:'选择'+kind,exact:true}).click()
      const modal=page.getByRole('dialog')
      await expect(page.locator(forbiddenControls)).toHaveCount(0)
      await modal.getByRole('button',{name:'下一页'}).click()
      await modal.getByRole('radio',{name:'候选2'}).check()
      await modal.getByRole('button',{name:'应用筛选'}).click()
    }
    await expect.poll(() => calls.some(u=>u.pathname==='/api/intents' && u.searchParams.get('propertyId')==='2'
      && u.searchParams.get('tenantUserId')==='2')).toBe(true)
    expect(calls.filter(u=>u.pathname.endsWith('-options') && u.searchParams.get('page')==='2')
      .every(u=>u.searchParams.get('snapshotToken')==='same-snapshot')).toBe(true)
    expect(calls.every(u=>!u.searchParams.has('q') && !u.searchParams.has('keyword'))).toBe(true)
  })
}
