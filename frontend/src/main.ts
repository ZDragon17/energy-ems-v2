import { createApp } from 'vue'
import { createPinia } from 'pinia'
// 全量 CSS 保留作样式兜底（手动 import 的 ElMessage 等 API 组件样式不受 unplugin 管理）；
// 组件 JS 经 unplugin-vue-components 按需注入（见 vite.config.ts），语言联动见 App.vue
import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import App from './App.vue'
import router from './router'
import './styles/tokens.css'
import './styles/index.css'
import { t } from './locales'
import { useTheme } from './composables/useTheme'

const app = createApp(App)

for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

// 启动即应用持久化主题（html.dark），避免首帧闪白
useTheme()

app.use(createPinia())
app.use(router)
app.config.globalProperties.$t = t
app.mount('#app')
