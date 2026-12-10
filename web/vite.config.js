import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
export default defineConfig({plugins: [vue()], server: {proxy: {
  '/api/auth': 'http://127.0.0.1:18081',
  '/api/trade': 'http://127.0.0.1:18082',
  '/api/ai': 'http://127.0.0.1:18083',
}}})
