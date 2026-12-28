import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'

const port = Number(process.env.ENJOY_BACKEND_PORT || '8088')
if (!Number.isInteger(port) || port < 1 || port > 65535)
  throw new Error('ENJOY_BACKEND_PORT 必须是 1 至 65535 之间的整数')
const backend = `http://127.0.0.1:${port}`
const agent = [24100,24200].includes(port) ? backend : port === 18088 ? 'http://127.0.0.1:18019' : 'http://127.0.0.1:8019'
const shared = fileURLToPath(new URL('../../rent-agent/web/src/', import.meta.url))

export default defineConfig({
  plugins: [vue()],
  // Shared source is compiled by the host. A second Vue runtime would break injected state.
  resolve: { dedupe: ['vue', 'lucide-vue-next'] },
  server: {
    fs: { allow: ['.', shared, fileURLToPath(new URL('../frontend-shared/', import.meta.url))] },
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: {
      '/api/agent/v1': { target: agent, changeOrigin: false },
      '/api': backend,
      '/ws': { target: backend, ws: true },
    },
  },
  // 预览端口运行模拟 API 测试，不能把测试凭证和 WebSocket 转到开发后端。
  preview: { host: '127.0.0.1', port: 4173, strictPort: true, proxy: {} },
})
