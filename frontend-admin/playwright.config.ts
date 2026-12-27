import { defineConfig, devices } from '@playwright/test'
// Workers inherit one directory per test run. Ignore paths and other untrusted input.
const stamp = process.env.ENJOY_PW_OUTPUT_ID
const run = stamp && /^\d{13}-\d+$/.test(stamp) ? stamp : Date.now() + '-' + process.pid
process.env.ENJOY_PW_OUTPUT_ID = run

export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  workers: 1,
  outputDir: '../.local/ms-261218/playwright/admin/' + run,
  reporter: [['list']],
  use: {
    baseURL: 'http://127.0.0.1:4174',
    channel: process.platform === 'win32' ? 'msedge' : undefined,
    trace: 'off',
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Edge'], viewport: { width: 1440, height: 1040 } } },
  ],
  webServer: {
    command: 'npm run preview',
    url: 'http://127.0.0.1:4174',
    reuseExistingServer: false,
    timeout: 30000,
  },
})
