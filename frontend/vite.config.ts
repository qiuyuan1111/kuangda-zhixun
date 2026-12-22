import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vitest/config'
import { loadEnv, type ProxyOptions } from 'vite'
import vue from '@vitejs/plugin-vue'

type DemoRole = 'STUDENT' | 'RESOURCE_ADMIN' | 'MONITOR_ADMIN' | 'GOVERNANCE_ADMIN'

function testTokenProxy(
  target: string,
  tokens: Partial<Record<DemoRole, string>>,
): ProxyOptions {
  return {
    target,
    changeOrigin: true,
    configure(proxy) {
      proxy.on('proxyReq', (proxyReq, req) => {
        const role = String(req.headers['x-demo-role'] ?? 'STUDENT').toUpperCase()
        const token = tokens[role as DemoRole]
        if (token) proxyReq.setHeader('Authorization', `Bearer ${token}`)
        proxyReq.removeHeader('x-demo-role')
      })
    },
  }
}

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  const token = (name: string) => env[name] || process.env[name] || ''
  const tokens: Partial<Record<DemoRole, string>> = {
    STUDENT: token('FRONTEND_DEMO_STUDENT_TOKEN'),
    RESOURCE_ADMIN: token('FRONTEND_DEMO_RESOURCE_ADMIN_TOKEN'),
    MONITOR_ADMIN: token('FRONTEND_DEMO_MONITOR_ADMIN_TOKEN'),
    GOVERNANCE_ADMIN:
      token('FRONTEND_DEMO_GOVERNANCE_ADMIN_TOKEN') || token('FRONTEND_DEMO_GOV_ADMIN_TOKEN'),
  }

  return {
    plugins: [vue()],
    resolve: {
      alias: {
        '@': fileURLToPath(new URL('./src', import.meta.url)),
      },
    },
    server: {
      port: 5173,
      proxy: {
        '/api/v1/governance': testTokenProxy('http://127.0.0.1:28085', tokens),
        '/api/v1/seatmap': testTokenProxy('http://127.0.0.1:28084', tokens),
        '/api/v1/search': testTokenProxy('http://127.0.0.1:28083', tokens),
        '/api/v1/resource': testTokenProxy('http://127.0.0.1:28081', tokens),
        '/api/v1/monitor': testTokenProxy('http://127.0.0.1:28082', tokens),
      },
    },
    test: {
      environment: 'node',
    },
  }
})
