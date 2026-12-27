/** 仅连接本次 test 网关和已登记的前端。由 infra/micro/runner.py 管理服务。 */
import { spawn } from 'node:child_process'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { baseURL, checkIsolation } from './lab-live.mjs'

const root = fileURLToPath(new URL('../', import.meta.url))
const mode = process.argv[2] ?? 'all'
if (!['all', 'views', 'journey', 'community', 'reading'].includes(mode))
  throw new Error('可选范围为 all、views、journey、community、reading')
await checkIsolation(baseURL)
async function run(script, args = [], settings = {}) {
  const env = { ...process.env, ...settings }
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
