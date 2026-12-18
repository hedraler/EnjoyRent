/** 提供仅供验收的 5273 代理，始终连接 18088，结束即关闭。 */
import { spawn } from 'node:child_process'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'

const root = fileURLToPath(new URL('../', import.meta.url))
const mode = process.argv[2] ?? 'all'
if (!['all', 'views', 'journey', 'community', 'reading'].includes(mode))
  throw new Error('可选范围为 all、views、journey、community、reading')
process.env.ENJOY_BACKEND_PORT = '18088'
const server = await createServer({
  root,
  configFile: resolve(root, 'vite.config.ts'),
  cacheDir: resolve(root, '../.local/browser-vite-user'),
  server: { host: '127.0.0.1', port: 5273, strictPort: true, hmr: false },
})
async function run(script, args = [], settings = {}) {
  const env = { ...process.env, ENJOY_USER_PORT: '5273', ...settings }
  if (!settings.ENJOY_PAGES) delete env.ENJOY_PAGES
  const child = spawn(process.execPath, [resolve(root, 'e2e', script), ...args], {
    cwd: root,
    env,
    windowsHide: true,
    stdio: 'inherit',
  })
  await new Promise((accept, reject) => {
    child.on('error', reject)
    child.on('close', (code) =>
      code === 0 ? accept() : reject(new Error(script + ' 未通过，退出码 ' + code)),
    )
  })
}
try {
  await server.listen()
  const result = await fetch('http://127.0.0.1:5273/api/health', {
    redirect: 'error',
    signal: AbortSignal.timeout(5000),
  })
  const service = await result.json()
  if (!result.ok || service.application !== 'enjoy-rent-backend' || service.status !== 'UP')
    throw new Error('隔离后端 18088 尚未就绪')
  if (mode === 'all' || mode === 'views') {
    await run('windows-workspace-live.mjs', [], {
      ENJOY_WIDTHS: '1440,1024,768,390,320',
      ENJOY_THEME: 'light',
    })
    await run('windows-workspace-live.mjs', [], { ENJOY_WIDTHS: '390', ENJOY_THEME: 'dark' })
  }
  if (mode === 'reading') {
    await run('windows-reading-live.mjs')
    await run('windows-workspace-live.mjs', [], {
      ENJOY_PAGES: 'business,post,ownerPost,creatorPost',
      ENJOY_WIDTHS: '1440,1280,1024,1023,901,900,768,390,320',
      ENJOY_THEME: 'light',
    })
  }
  if (mode === 'all' || mode === 'journey') await run('windows-journey-live.mjs')
  if (mode === 'all' || mode === 'community') await run('windows-journey-live.mjs', ['--community'])
} finally {
  await server.close()
}
