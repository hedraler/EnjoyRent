// Only origins and accounts created for the isolated local browser lab.
import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { readFile, writeFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('../../', import.meta.url))
const config = JSON.parse(await readFile(resolve(root, '.local/ms-261218/lab.json'), 'utf8'))
export const backend = 'http://127.0.0.1:24200'
export const baseURL = 'http://127.0.0.1:24231'
export const adminURL = 'http://127.0.0.1:24232'
export const agent = backend + '/api/agent/v1'
export const issuer = 'erms-test'
export function demoPassword() {
  assert.ok(config.DEMO_PASSWORD && config.MAIL_PASSWORD)
  return config.DEMO_PASSWORD
}
export async function verifyEnvironment(request) {
  const {index, vectors} = await (await request.get(agent + '/health', { maxRedirects: 0 })).json()
  assert.ok(index?.environment === 'test' && vectors === 'offline')
  assert.equal(index.engine, 'milvus-standalone')
}
export async function issueEmail(request, email) {
  assert.ok(/^[a-z0-9_-]+@example\.invalid$/.test(email))
  const issued = await request.post(backend + '/api/auth/register/email-code', {
    data: { email }, maxRedirects: 0,
  })
  assert.equal(issued.status(), 200)
  const { batchId } = (await issued.json()).data
  assert.ok(batchId)
  const code = await takeMail(request, email)
  return { email, batchId, code }
}
export async function takeMail(request, email) {
  assert.ok(/^[a-z0-9_-]+@example\.invalid$/.test(email))
  const response = await request.post('http://127.0.0.1:24221/take', {
    data: email, maxRedirects: 0, headers: { authorization: 'Bearer ' + config.MAIL_PASSWORD },
  })
  assert.equal(response.status(), 200)
  const code = await response.text()
  assert.ok(/^\d{6}$/.test(code))
  return code
}
export async function register(request, account) {
  const email = randomBytes(13).toString('hex') + '@example.invalid'
  const data = { ...account, ...(await issueEmail(request, email)) }
  const response = await request.post(backend + '/api/auth/register', { data, maxRedirects: 0 })
  assert.equal(response.status(), 201)
  return response
}

export const evidenceRoot = resolve(root, '../EnjoyRent微服务改造/证据/06')
export const uniqueRun = () => new Date().toISOString().replace(/[:.]/g, '-') + '-' + randomBytes(3).toString('hex')
export async function checkIsolation(...origins) {
  const json = async url => {
    const res = await fetch(url, {redirect: 'error', signal: AbortSignal.timeout(8500)})
    assert.ok(res.ok)
    return res.json()
  }
  const gateway = await json(backend + '/actuator/health')
  assert.equal(gateway.status, 'UP')
  const { components, status } = await json('http://127.0.0.1:24201/actuator/health')
  assert.equal(status, 'UP')
  for (const name of ['db','redis','cachePermit']) assert.equal(components[name]?.status,'UP')
  for (const origin of new Set([backend, ...origins])) {
    assert.ok([backend, baseURL, adminURL].includes(origin))
    const {index, vectors} = await json(origin + '/api/agent/v1/health')
    assert.ok(index?.environment === 'test' && vectors === 'offline' && index.engine === 'milvus-standalone')
  }
}
export function shield(page) {
  return {
    animations: 'disabled',
    maskColor: '#dce9eb',
    mask: [page.locator('input[type=password],input[type=email],input[autocomplete=username],[autocomplete=one-time-code],input[autocomplete=tel],.ob-code,.bn-code,.ol-document,.ol-signatures,.ol-consent,.oi-evidence img,.ol-people,.ol-person,.oi-attachments,.ol-contract-switch,.ob-address,.bn-signatures,.bn-contract-body,.contract-text,.signature-record,.contract-consent,#profile-email,#profile-contact,.contract-choice span:first-of-type,.bn-fields,.ob-record-meta,.messages-preview,[role=log],.case-receipts p,.property-editor input[readonly],.property-editor #property-basic select,.account-name,.identity-number,.op-row h2,.review-queue button strong,.review-queue button span,.review-detail header h2,.review-detail > .row-between .hint,.review-detail > .row-between h2,.review-detail .review-address,.review-detail .review-materials img,.review-detail .detail-list,.review-detail .creator-review-body,.review-detail > p:not(.quiet-note),.review-decision input,.record-row .reason,.record-row .resolution,.admin-user,.review-materials img,.user-name,.profile-name')],
  }
}

export async function supervised(kind) {
  const run = process.env.ENJOY_BROWSER_RUN
  assert.ok(process.env.ENJOY_BROWSER_MODE === 'micro' && /^[a-z-]+$/.test(kind))
  assert.equal(process.env.ENJOY_BROWSER_KIND, kind)
  assert.ok(/^[0-9a-f-]{36}$/.test(run))
  await checkIsolation(baseURL, adminURL)
  const out = resolve(evidenceRoot,kind,run)
  const records = [], failures = [], sessions = new Set(), pending = []
  function observe(page) {
    page.on('pageerror', e => failures.push({event:'pageerror',type:e.name}))
    page.on('response', r => {
      const {origin, pathname} = new URL(r.url())
      if (![baseURL,adminURL].includes(origin) || !pathname.startsWith('/api/')) return
      records.push({page: origin === adminURL ? 'admin' : 'user', method:r.request().method(),
        path:pathname.replace(/[a-f0-9-]{24,}/gi,'{id}'), status:r.status(), request:r.headers()['x-request-id']})
      if (r.ok() && ['/api/auth/login','/api/auth/refresh'].includes(pathname))
        pending.push(r.json().then(x => sessions.add(x.data.refreshToken)).catch(() => failures.push({event:'response'})))
    })
    return page
  }
  async function finish() {
    await Promise.all(pending)
    for (const refreshToken of sessions) {
      const response = await fetch(backend+'/api/auth/logout',{method:'POST',redirect:'error',
        headers:{'Content-Type':'application/json'},body:JSON.stringify({refreshToken}),signal:AbortSignal.timeout(8000)})
      if (!response.ok) failures.push({event:'cleanup',status:response.status})
    }
    await writeFile(resolve(out,'network.json'),JSON.stringify({records,failures,sessions:sessions.size},null,2))
    assert.deepEqual(failures,[])
  }
  return { out, base:baseURL, adminURL, backend, shield, observe, finish, sessions }
}
