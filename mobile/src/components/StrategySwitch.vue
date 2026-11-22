<template>
  <view class="strategy">
    <view class="notice">
      <uni-icons type="info-filled" size="14" color="#b45309" />
      <text class="notice-text">切换的是「{{ deviceName }}」所在站点的运行策略（站点级），由执行引擎按策略调度；执行引擎默认演练模式，不会直接操作电池充放电。</text>
    </view>

    <view v-if="loading" class="state-text text-muted">加载当前策略...</view>
    <view v-else-if="error" class="state-text error">{{ error }}</view>
    <view v-else class="current">
      <text class="text-muted">当前策略：</text>
      <text v-if="current" class="current-value">{{ current.modeName || current.mode }}（v{{ current.versionNo ?? '-' }}，{{ fmtTime(current.updateTime) }}）</text>
      <text v-else class="current-value">站点尚未下发策略</text>
    </view>

    <view class="modes">
      <view
        v-for="m in STRATEGY_MODES"
        :key="m.mode"
        class="mode"
        :class="{ active: current?.mode === m.mode, disabled: submitting }"
        @tap="onSelect(m.mode, m.name)"
      >
        <view class="mode-head">
          <text class="mode-name">{{ m.name }}</text>
          <view v-if="current?.mode === m.mode" class="mode-badge">生效中</view>
        </view>
        <text class="mode-desc">{{ m.desc }}</text>
      </view>
    </view>

    <text v-if="!isAdmin" class="text-muted hint">策略下发仅管理员可用，提交后由后端校验权限。</text>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import {
  STRATEGY_MODES,
  getCurrentStrategy,
  dispatchStrategy,
  type CurrentStrategy,
  type StrategyModeCode
} from '@/api/strategy'
import { errMsg } from '@/api/request'
import { fmtTime } from '@/utils/format'
import { useUserStore } from '@/stores/user'

const props = defineProps<{ deviceId: number; deviceName: string }>()

const userStore = useUserStore()
const isAdmin = computed(() => userStore.isAdmin)

const current = ref<CurrentStrategy | null>(null)
const loading = ref(false)
const error = ref('')
const submitting = ref(false)

// 复审 M2-05：切换目标设备时并发请求守卫——慢的旧响应不得覆盖当前策略回显
// （report.vue:93 requestSeq 同款口径）
let loadSeq = 0

async function loadCurrent() {
  const mine = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const result = await getCurrentStrategy(props.deviceId)
    if (mine === loadSeq) current.value = result
  } catch (e) {
    if (mine !== loadSeq) return
    error.value = errMsg(e)
  } finally {
    if (mine === loadSeq) loading.value = false
  }
}

function confirmModal(content: string): Promise<boolean> {
  return new Promise((resolve) => {
    uni.showModal({ title: '切换站点运行模式', content, success: (r) => resolve(r.confirm), fail: () => resolve(false) })
  })
}

async function onSelect(mode: StrategyModeCode, name: string) {
  if (submitting.value || current.value?.mode === mode) return
  // 下发会生成新的站点策略版本并替换当前 active 版本，必须二次确认
  const ok = await confirmModal(
    `将「${props.deviceName}」所在站点的运行策略切换为「${name}」，会发布新的策略版本并替换当前生效策略。执行引擎默认演练模式，不直接操作电池。确认提交？`
  )
  if (!ok) return
  submitting.value = true
  try {
    await dispatchStrategy(props.deviceId, mode)
    uni.showToast({ title: '策略已下发', icon: 'success' })
    await loadCurrent()
  } catch (e) {
    // 非管理员会被后端拒绝，原样展示后端 message
    uni.showModal({ title: '下发失败', content: errMsg(e), showCancel: false })
  } finally {
    submitting.value = false
  }
}

watch(() => props.deviceId, () => loadCurrent(), { immediate: true })
</script>

<style scoped>
.notice {
  display: flex;
  flex-direction: row;
  align-items: flex-start;
  background: rgba(245, 158, 11, 0.1);
  font-size: 24rpx;
  padding: 18rpx 20rpx;
  border-radius: 14rpx;
  gap: 10rpx;
}

.notice-text {
  flex: 1;
  color: var(--warning-text);
  line-height: 1.5;
}

.state-text,
.current {
  margin-top: 20rpx;
  font-size: 26rpx;
}

.current-value {
  color: var(--text-1);
  font-weight: 500;
}

.error {
  color: var(--danger-text);
}

/* 模式卡：选中=品牌描边+淡底+生效徽标（与 Web 策略面板同语言） */
.modes {
  display: flex;
  flex-wrap: wrap;
  margin: 16rpx -8rpx 4rpx;
}

.mode {
  width: calc(50% - 16rpx);
  margin: 8rpx;
  padding: 22rpx;
  box-sizing: border-box;
  border: 2rpx solid var(--hairline);
  border-radius: 16rpx;
  background: var(--bg-page);
  display: flex;
  flex-direction: column;
  transition: all 0.18s ease;
}

.mode.active {
  border-color: var(--brand);
  background: var(--brand-tint);
}

.mode.disabled {
  opacity: 0.6;
}

.mode-head {
  display: flex;
  flex-direction: row;
  align-items: center;
  justify-content: space-between;
}

.mode-name {
  font-size: 28rpx;
  font-weight: 600;
  color: var(--text-1);
}

.mode.active .mode-name {
  color: var(--brand);
}

.mode-badge {
  font-size: 18rpx;
  color: var(--brand);
  background: rgba(0, 113, 227, 0.14);
  border-radius: 999rpx;
  padding: 2rpx 12rpx;
}

.mode-desc {
  font-size: 22rpx;
  color: var(--text-3);
  margin-top: 8rpx;
  line-height: 1.4;
}

.hint {
  display: block;
  margin-top: 12rpx;
}
</style>
