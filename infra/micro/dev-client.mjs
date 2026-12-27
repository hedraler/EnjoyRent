// Manual npm run dev. Keep the portal, /api, SSE and WebSocket in the same environment.
import { basename, resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

const ui = basename(process.cwd())
const offset = { 'frontend-user': 31, 'frontend-admin': 32 }[ui]
if (!offset) throw new Error('Run from frontend-user or frontend-admin.')
const args = process.argv.slice(2)
if (args.length > 1 || (args.length === 1 && args[0] !== '--test')) {
  throw new Error('Use npm run dev, or npm run dev -- --test for the test gateway.')
}
const selected = args.length ? '24200' : process.env.ENJOY_BACKEND_PORT || '24100'
if (!['24100', '24200'].includes(selected)) throw new Error('Expected a local EnjoyRent microservice gateway.')
process.env.ENJOY_BACKEND_PORT = selected
const res = await fetch('http://127.0.0.1:' + selected + '/api/health', {
  signal: AbortSignal.timeout(6000),
  redirect: 'error',
})
const health = res.ok ? await res.json() : {}
if (health.application !== 'enjoy-gateway' || health.status !== 'UP' || !res.headers.get('X-Request-ID')) {
  throw new Error('Start the corresponding local gateway first.')
}
const vite = resolve('node_modules/vite/bin/vite.js')
process.argv = [process.execPath, vite, '--host', '127.0.0.1', '--port', String(Number(selected) + offset), '--strictPort']
await import(pathToFileURL(vite).href)
