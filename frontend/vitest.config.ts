import { defineConfig, mergeConfig } from 'vitest/config'
import viteConfig from './vite.config'

// Node 25+ 内置 localStorage 全局会遮蔽 jsdom 的实现（无 --localstorage-file 时为 undefined），需在 worker 里关掉
const execArgv = process.allowedNodeEnvironmentFlags.has('--experimental-webstorage')
  ? ['--no-experimental-webstorage']
  : []

// 复用 vite 配置（@ 别名、Vue 插件）；e2e 目录归 Playwright，单测不收
export default mergeConfig(
  viteConfig,
  defineConfig({
    test: {
      environment: 'jsdom',
      include: ['src/**/*.spec.ts'],
      restoreMocks: true,
      pool: 'forks',
      poolOptions: { forks: { execArgv } }
    }
  })
)
