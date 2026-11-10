<template>
  <div class="not-found">
    <div class="code">404</div>
    <div class="msg">页面不存在或已被移除</div>
    <el-button type="primary" @click="$router.push('/dashboard')">返回首页</el-button>
  </div>
</template>

<style scoped>
.not-found {
  height: 100vh;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  background: var(--bg-page);
}
.code {
  font-size: 72px;
  font-weight: 700;
  color: var(--brand-600);
  line-height: 1;
}
.msg {
  color: var(--text-secondary);
  margin-bottom: 12px;
}
</style>
