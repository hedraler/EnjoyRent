import { shield } from './lab-live.mjs'
// 核对打开的记录与详情响应，只读查看报价和申请表，不改变合作关系。
import { expect } from '@playwright/test'

const amount = fen => '¥' + (fen / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })

async function readDetail(page, trigger, path) {
  await expect(trigger).toBeVisible()
  const [response] = await Promise.all([
    page.waitForResponse(r => path.test(new URL(r.url()).pathname) && r.request().method() === 'GET'),
    trigger.click(),
  ])
  if (!response.ok()) throw new Error('未能读取合作详情')
  return (await response.json()).data
}

async function openQuote(page, drawer) {
  const row = page.locator('.ow-record-row').first()
  const { quote, home } = await readDetail(page, row, /^\/api\/owner\/workspace\/offers\/\d+$/)
  await expect(row).toContainText('报价 #' + quote.id)
  await expect(drawer).toContainText('合作申请 #' + quote.id)
  if (home.unit) {
    await expect(row).toContainText(home.unit)
    await expect(drawer.locator('.ow-detail-property')).toContainText(home.unit)
  }
  const fields = [quote.arrivalFen, quote.arrivalFeeFen, quote.arrivalNetFen,
    quote.dealFen, quote.dealFeeFen, quote.dealNetFen]
  expect(fields.every(Number.isSafeInteger)).toBe(true)
  expect(quote.arrivalFeeFen + quote.arrivalNetFen).toBe(quote.arrivalFen)
  expect(quote.dealFeeFen + quote.dealNetFen).toBe(quote.dealFen)
  await expect(drawer.locator('.ow-rewards tbody td')).toHaveText(fields.map(amount))
  await expect(drawer.locator('.ow-quote-total strong')).toHaveText(amount(quote.arrivalFen + quote.dealFen))
}

async function openApplication(page, drawer) {
  const card = page.locator('.cd-card').first()
  const property = await readDetail(page, card.getByRole('button', { name: '申请合作' }),
    /^\/api\/creator\/discovery\/properties\/\d+$/)
  await expect(card.locator('h2')).toHaveText(property.title)
  await expect(drawer.locator('.cd-selected-property h3')).toHaveText(property.title)
  expect(property.units.length).toBeGreaterThan(0)
  await expect(drawer.locator('.cd-unit-option strong')).toHaveText(property.units.map(unit => unit.name))
  await expect(drawer.locator('input[type=radio]:checked')).toHaveValue(String(property.units[0].unitId))
  await expect(drawer.getByLabel('授权截止时间', { exact: true })).toBeVisible()
  await expect(drawer.locator('.cm-estimate .cm-detail-pair strong')).toHaveText(['¥ 19.88', '¥ 994.00'])
  await expect(drawer.getByRole('button', { name: '取消', exact: true })).toBeVisible()
  await expect(drawer.getByRole('button', { name: '提交合作申请' })).toBeEnabled()
}

export async function inspectPartnership(page, role, screenshot) {
  const owner = role === 'owner'
  const drawer = page.getByRole('dialog', { name: owner ? '推广合作申请' : '申请合作', exact: true })
  let writes = 0
  const onRequest = request => {
    if (request.method() !== 'GET' && /^\/api\/cooperations(?:\/|$)/.test(new URL(request.url()).pathname)) writes++
  }
  page.on('request', onRequest)
  try {
    if (owner) await openQuote(page, drawer)
    else await openApplication(page, drawer)
    const close = drawer.getByRole('button', { name: owner ? '关闭详情' : '关闭抽屉' })
    await expect(close).toBeVisible()
    await expect(drawer.getByRole('alert')).toHaveCount(0)
    await drawer.evaluate(async node => {
      await document.fonts.ready
      await Promise.all([...node.querySelectorAll('img')].map(image => image.decode()))
    })
    const metrics = await drawer.evaluate(node => {
      const body = node.querySelector('.ow-drawer-body, .cm-drawer-body')
      const fields = [...node.querySelectorAll(
        '.ow-rewards, .ow-rewards td, .ow-detail-property strong, .ow-quote-total > *, ' +
        '.cd-selected-property h3, .cd-unit-option, .cm-field input, .cm-estimate, .cm-detail-pair strong, button',
      )]
      const box = node.getBoundingClientRect()
      return {
        viewportOverflow: Math.ceil(Math.max(0, -box.left, -box.top, box.right - innerWidth, box.bottom - innerHeight)),
        bodyOverflow: Math.max(0, node.scrollWidth - node.clientWidth, body.scrollWidth - body.clientWidth),
        fields: fields.length,
        clipped: fields.filter(field => {
          const rect = field.getBoundingClientRect()
          return !rect.width || rect.left < -1 || rect.right > innerWidth + 1 ||
            (!field.matches('input') && (field.scrollWidth > field.clientWidth + 1 || field.scrollHeight > field.clientHeight + 1)) ||
            (field.matches('button') && !body.contains(field) && (rect.top < -1 || rect.bottom > innerHeight + 1))
        }).length,
      }
    })
    await page.screenshot({ path: screenshot, ...shield(page) })
    await close.click()
    await expect(drawer).toBeHidden()
    return { ...metrics, writes }
  } finally {
    page.off('request', onRequest)
  }
}
