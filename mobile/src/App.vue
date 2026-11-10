<script setup lang="ts">
import { onLaunch, onShow, onHide } from '@dcloudio/uni-app'

onLaunch(() => {
  // 应用启动：可在此做登录态校验、版本检查
})

onShow(() => {})

onHide(() => {})
</script>

<style>
/* =====================================================
 * 全局设计 token（与 Web 端 tokens.css 同一品牌语言：Apple 蓝）
 * 移动端固定亮色主题；rpx 为响应式单位
 * ===================================================== */
/* #ifdef H5 */
/* H5 根节点兜底底色：uni-page-body 高度不满屏时透出的区域保持页面底色 */
html,
body {
  background-color: #f5f5f7;
}
/* #endif */

page {
  --brand: #0071e3;
  --brand-deep: #0058b8;
  --brand-tint: rgba(0, 113, 227, 0.1);
  --success: #30b15c;
  --success-text: #1f8a45;
  --warning: #f59e0b;
  --warning-text: #b45309;
  --danger: #ff3b30;
  --danger-text: #d70015;
  --info: #8e8e93;
  --bg-page: #f5f5f7;
  --bg-card: #ffffff;
  --text-1: #1d1d1f;
  --text-2: #6e6e73;
  --text-3: #8e8e93;
  --hairline: rgba(0, 0, 0, 0.07);

  background-color: var(--bg-page);
  font-size: 28rpx;
  color: var(--text-1);
  font-family: -apple-system, BlinkMacSystemFont, 'SF Pro Text', 'Helvetica Neue',
    Segoe UI, Arial, Roboto, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft Yahei',
    sans-serif;
  -webkit-font-smoothing: antialiased;
}

/* ---- 通用卡片：白底 + 大圆角 + 轻阴影（无边框） ---- */
.card {
  background: var(--bg-card);
  border-radius: 24rpx;
  padding: 28rpx;
  margin: 20rpx 24rpx;
  box-shadow: 0 2rpx 6rpx rgba(0, 0, 0, 0.03), 0 8rpx 24rpx rgba(0, 0, 0, 0.04);
}

.card-title {
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text-1);
  margin-bottom: 24rpx;
}

/* ---- 文本语义 ---- */
.text-muted {
  color: var(--text-3);
  font-size: 24rpx;
}

.text-secondary {
  color: var(--text-2);
}

.text-brand {
  color: var(--brand);
}

.error-text {
  color: var(--danger-text);
  font-size: 26rpx;
}

/* ---- 布局工具 ---- */
.flex-row {
  display: flex;
  flex-direction: row;
  align-items: center;
}

.flex-between {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

/* ---- 状态点标（与 Web StatusTag 同语言：色点 + 同色淡底文字） ---- */
.chip {
  display: inline-flex;
  flex-direction: row;
  align-items: center;
  padding: 4rpx 16rpx 4rpx 12rpx;
  border-radius: 999rpx;
  font-size: 22rpx;
  font-weight: 500;
}

.chip-dot {
  width: 12rpx;
  height: 12rpx;
  border-radius: 50%;
  margin-right: 8rpx;
}

.chip.success {
  background: rgba(48, 177, 92, 0.12);
  color: var(--success-text);
}
.chip.success .chip-dot {
  background: var(--success);
}
.chip.warning {
  background: rgba(245, 158, 11, 0.14);
  color: var(--warning-text);
}
.chip.warning .chip-dot {
  background: var(--warning);
}
.chip.danger {
  background: rgba(255, 59, 48, 0.1);
  color: var(--danger-text);
}
.chip.danger .chip-dot {
  background: var(--danger);
}
.chip.info {
  background: rgba(142, 142, 147, 0.14);
  color: var(--text-2);
}
.chip.info .chip-dot {
  background: var(--info);
}
.chip.brand {
  background: var(--brand-tint);
  color: var(--brand);
}
.chip.brand .chip-dot {
  background: var(--brand);
}

/* ---- 空态 ---- */
.empty-text {
  text-align: center;
  padding: 60rpx 0;
  color: var(--text-3);
  font-size: 26rpx;
}
</style>
