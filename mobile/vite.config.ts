import { defineConfig } from 'vite'
import uni from '@dcloudio/vite-plugin-uni'
import { resolve } from 'path'

// uni-app Vite 配置
// 必须用 @dcloudio/vite-plugin-uni 而非 @vitejs/plugin-vue：
// 后者不处理 pages.json / 条件编译 / uni 组件，`uni` CLI 也无法启动
export default defineConfig({
  plugins: [uni()],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src')
    }
  },
  server: {
    port: 5173,
    proxy: {
      // H5 开发时把 /api 代理到后端（8081），浏览器同源访问，避免跨域
      '/api': {
        target: 'http://localhost:8081',
        changeOrigin: true
      }
    }
  }
})
