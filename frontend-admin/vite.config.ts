import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'

const port = process.env.ENJOY_BACKEND_PORT || '8088'
if (!/^\d{1,5}$/.test(port) || Number(port) < 1 || Number(port) > 65535) throw new Error('后端端口无效')
const backend = 'http://127.0.0.1:' + port

export default defineConfig({
  plugins: [vue()],
  server: {
    fs: { allow: ['.', fileURLToPath(new URL('../frontend-shared/', import.meta.url))] },
    host: '127.0.0.1',
    port: 5174,
    strictPort: true,
    proxy: {
      '/api': backend,
      '/ws': { target: backend, ws: true },
    },
  },
  preview: { host: '127.0.0.1', port: 4174, strictPort: true, proxy: {} },
})
