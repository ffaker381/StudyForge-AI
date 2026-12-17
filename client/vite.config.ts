import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig(({ mode }) => {
  const { SERVER_PORT = '9090' } = loadEnv(mode, '..', 'SERVER_PORT')
  const proxy = { '/api': 'http://127.0.0.1:' + SERVER_PORT }
  return {
    plugins: [vue()],
    server: { host: '127.0.0.1', port: 5173, proxy },
    preview: { host: '127.0.0.1', proxy }
  }
})
