<template>
  <view class="strategy">
    <view class="notice">
      <text>切换的是「{{ deviceName }}」所在站点的运行策略（站点级），由执行引擎按策略调度；执行引擎默认演练模式，不会直接操作电池充放电。</text>
    </view>

    <view v-if="loading" class="state-text text-muted">加载当前策略...</view>
    <view v-else-if="error" class="state-text error">{{ error }}</view>
    <view v-else class="current">
      <text class="text-muted">当前策略：</text>
      <text v-if="current">{{ current.modeName || current.mode }}（v{{ current.versionNo ?? '-' }}，{{ fmtTime(current.updateTime) }}）</text>
      <text v-else>站点尚未下发策略</text>
    </view>

    <view class="modes">
      <view
        v-for="m in STRATEGY_MODES"
        :key="m.mode"
        class="mode"
        :class="{ active: current?.mode === m.mode, disabled: submitting }"
        @tap="onSelect(m.mode, m.name)"
      >
        <text class="mode-name">{{ m.name }}</text>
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

async function loadCurrent() {
  loading.value = true
  error.value = ''
  try {
    current.value = await getCurrentStrategy(props.deviceId)
  } catch (e) {
    error.value = errMsg(e)
  } finally {
    loading.value = false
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
  background: #fff8e6;
  color: #8a6d1f;
  font-size: 24rpx;
  padding: 16rpx;
  border-radius: 12rpx;
}

.state-text,
.current {
  margin-top: 20rpx;
  font-size: 26rpx;
}

.error {
  color: #ff3b30;
}

.modes {
  display: flex;
  flex-wrap: wrap;
  margin: 12rpx -8rpx 0;
}

.mode {
  width: calc(50% - 16rpx);
  margin: 8rpx;
  padding: 20rpx;
  box-sizing: border-box;
  border: 2rpx solid #eee;
  border-radius: 12rpx;
  display: flex;
  flex-direction: column;
}

.mode.active {
  border-color: #1aad19;
  background: #f0faf0;
}

.mode.disabled {
  opacity: 0.6;
}

.mode-name {
  font-size: 28rpx;
  font-weight: 600;
}

.mode-desc {
  font-size: 22rpx;
  color: #999;
  margin-top: 6rpx;
}

.hint {
  display: block;
  margin-top: 12rpx;
}
</style>
