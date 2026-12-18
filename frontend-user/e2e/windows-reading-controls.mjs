/** 在页面上下文测量首屏控件。页面整体未溢出时，内部文字或点击区域仍可能被遮挡。 */
export function inspectReadingControls(kind) {
  const errors = []
  const scope = document.querySelector(
    kind === 'notice'
      ? 'main .bn-head'
      : kind === 'property'
        ? '.property-post-dialog[open]'
        : '.post-detail-v2',
  )
  const check = (selector, expected, clickable = true) => {
    const nodes = Array.from(scope?.querySelectorAll(selector) ?? [])
    if (nodes.length !== expected) errors.push(selector + ' 数量异常')
    for (const node of nodes) {
      const box = node.getBoundingClientRect()
      const middle = document.elementFromPoint(box.left + box.width / 2, box.top + box.height / 2)
      if (
        !box.width ||
        !box.height ||
        box.left < -1 ||
        box.right > innerWidth + 1 ||
        box.top < -1 ||
        box.bottom > innerHeight + 1 ||
        getComputedStyle(node).visibility === 'hidden' ||
        node.scrollWidth > node.clientWidth + 1 ||
        node.scrollHeight > node.clientHeight + 1
      )
        errors.push(selector + ' 裁切或越界')
      if (clickable && !node.contains(middle)) errors.push(selector + ' 点击受阻')
    }
    return nodes
  }
  if (kind === 'notice') {
    const fields = [
      ...check('h1', 1, false),
      ...check(':scope > div > span', 1, false),
      ...check('.bn-filter', 1),
    ]
    for (const field of fields) {
      const range = document.createRange()
      range.selectNodeContents(field.lastChild ?? field)
      if ([...range.getClientRects()].filter((r) => r.width).length !== 1)
        errors.push('通知标题、未读数或开关换行')
    }
    const track = scope?.querySelector('.bn-filter i')?.getBoundingClientRect()
    if (!track || track.width < 32 || track.height < 19 || fields[2]?.clientHeight < 40)
      errors.push('未读开关被压缩')
    return { kind, fields: fields.length, errors }
  }
  const property = kind === 'property'
  const fields = [
    ...check('.discussion-composer textarea', 1),
    ...check(
      property ? '.post-action-buttons button' : '.discussion-footer-actions button',
      property ? 3 : 4,
    ),
    ...check(property ? '.post-property-link' : '.user-post-copy > header .public-avatar', 1),
  ]
  if (!property) fields.push(...check('.user-post-copy > header .post-author-name', 1))
  const reading = scope?.querySelector('.post-discussion-reading')
  if (!reading || reading.clientHeight < 70 || reading.scrollWidth > reading.clientWidth + 1)
    errors.push('正文不可读或横向越界')
  return { kind, fields: fields.length, errors }
}
