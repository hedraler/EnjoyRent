import { expect, test } from '@playwright/test'
test('管理端不提供注册，普通账号登录不能保存管理令牌或读取审核队列', async ({ page }) => {
  const calls: string[] = []
  await page.route('**/api/**', (route) => {
    const path = new URL(route.request().url()).pathname
    calls.push(path)
    return route.fulfill({
      json: {
        code: 0,
        message: '成功',
        data:
          path === '/api/auth/login'
            ? {
                accessToken: 'ordinary',
                refreshToken: 'ordinary-refresh',
                user: { id: 42, username: 'tenant', roles: ['TENANT'] },
              }
            : null,
      },
    })
  })
  await page.goto('/admin')
  await expect(page.getByRole('heading', { name: '享租客管理端登录', exact: true })).toBeVisible()
  await expect(page.getByRole('button', { name: /注册/ })).toHaveCount(0)
  await page.getByLabel('用户名', { exact: true }).fill('tenant')
  await page.getByLabel('密码', { exact: true }).fill('TestRent123!')
  await page.getByRole('button', { name: '登录管理端', exact: true }).click()
  await expect(page.getByRole('alert')).toHaveText('此账号没有管理端权限')
  expect(await page.evaluate(() => localStorage.getItem('enjoy-rent.admin.tokens'))).toBeNull()
  expect(calls.filter((path) => path.startsWith('/api/admin/'))).toHaveLength(0)
  expect(calls.filter((path) => path === '/api/auth/logout')).toHaveLength(1)
  await expect(page.getByLabel('密码', { exact: true })).toHaveValue('')
})
