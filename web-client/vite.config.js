import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'
import process from 'node:process'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const proxy = {
    '^/api(?:/|$)': {
      target: env.CORE_API_TARGET || 'http://127.0.0.1:8081',
      changeOrigin: true,
      rewrite: (path) => path.replace(/^\/api/, ''),
    },
    '^/operations/machines$': {
      target: env.NOTIFICATION_API_TARGET || 'http://127.0.0.1:8082',
      changeOrigin: true,
      rewrite: () => '/machines',
    },
    '^/operations/readiness$': {
      target: env.MCP_HEALTH_TARGET || 'http://127.0.0.1:8083',
      changeOrigin: true,
      rewrite: () => '/actuator/health/readiness',
    },
  }
  return { plugins: [react()], server: { proxy }, preview: { proxy } }
})
