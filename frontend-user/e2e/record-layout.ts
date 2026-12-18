import { expect, type Locator } from '@playwright/test'

/** 业务列表应直接显示办理所需的文字和金额，外层无滚动时也检查单个字段。 */
export async function expectRecordLayout(panel: Locator, selector: string, context: string) {
  const result = await panel.evaluate((scope, filter) => {
    const box = scope.getBoundingClientRect()
    const nodes = Array.from(scope.querySelectorAll(filter)).filter((node) => node.getClientRects().length)
    const clipped = nodes.filter((node) => {
      const rect = node.getBoundingClientRect()
      return (
        rect.left < box.left - 1 ||
        rect.right > box.right + 1 ||
        node.scrollWidth > node.clientWidth + 1 ||
        node.scrollHeight > node.clientHeight + 1
      )
    })
    return {
      missing: nodes.length === 0,
      scroll: Math.max(0, scope.scrollWidth - scope.clientWidth),
      clipped: [...new Set(clipped.map((node) => node.className || node.tagName))],
    }
  }, selector)
  expect.soft(result, context).toEqual({ missing: false, scroll: 0, clipped: [] })
}
