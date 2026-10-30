<template>
  <!-- ElConfigProvider 使 Element Plus 组件语言随全局 locale 响应式切换
       （原 app.use(ElementPlus, {locale}) 仅启动时求值一次，切换语言实际不生效） -->
  <el-config-provider :locale="epLocale">
    <router-view />
  </el-config-provider>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import enUs from 'element-plus/es/locale/lang/en'
import { locale } from '@/locales'

// 语言包按当前 locale 惰性切换（组件模板经 unplugin 按需解析，无全量 JS 引入）
const epLocale = computed(() => (locale.value === 'en' ? enUs : zhCn))
</script>
