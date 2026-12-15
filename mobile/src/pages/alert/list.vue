<template>
  <view class="alert-list">
    <view
      v-for="a in list"
      :key="a.id"
      class="card alert-card"
      @tap="toggle(a)"
    >
      <view class="flex-between">
        <view class="flex-row">
          <view class="dot" :class="levelClass(a.level)"></view>
          <text class="alert-title">{{ a.levelLabel || a.level }}</text>
        </view>
        <text class="text-muted">{{ fmtTime(a.occurTime) }}</text>
      </view>
      <view class="flex-row sub">
        <text class="alert-msg">{{ a.message }}</text>
        <view class="chip" :class="statusChip(a.status)">
          <view class="chip-dot" />
          <text>{{ statusText(a.status) }}</text>
        </view>
      </view>
      <view v-if="a.expanded" class="detail">
        <text class="detail-text">指标 {{ a.metric || '-' }} = {{ a.value ?? '-' }}</text>
        <view class="flex-row detail-nav">
          <text class="text-secondary">站点 {{ a.siteId ? '#' + a.siteId : '未知' }}</text>
          <text v-if="a.deviceId" class="mark-read" @tap.stop="openDevice(a.deviceId)">查看设备 ›</text>
        </view>
        <!-- ack/转工单后端为 SUPER_ADMIN|admin 角色门：普通用户隐藏（点了必 403） -->
        <view class="flex-row">
          <text
            v-if="userStore.isAdmin && a.status === 'active'"
            class="mark-read"
            @tap.stop="onAck(a)"
          >确认告警</text>
          <!-- M2-17：恢复告警（后端 active/ack → recovered 幂等，admin 角色门，与 Web 端 Center.vue 对齐） -->
          <text
            v-if="userStore.isAdmin && (a.status === 'active' || a.status === 'ack')"
            class="mark-recover"
            @tap.stop="onRecover(a)"
          >恢复</text>
          <text v-if="userStore.isAdmin" class="mark-transfer" @tap.stop="onTransfer(a)">转工单</text>
        </view>
      </view>
    </view>

    <view v-if="!list.length" class="card">
      <view class="empty-text">{{ loading ? '加载中...' : (error || '暂无告警') }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { onPullDownRefresh, onReachBottom } from '@dcloudio/uni-app'
import { getAlertList, ackAlert, recoverAlert, transferToWorkOrder, type AlertItem } from '@/api/alert'
import { useUserStore } from '@/stores/user'
import { fmtTime } from '@/utils/format'

const userStore = useUserStore()

interface AlertVM extends AlertItem {
  expanded: boolean
}

const list = ref<AlertVM[]>([])
const error = ref('')
/** 分页状态：此前固定取第 1 页 20 条，第 21 条起永远不可见（P2） */
const pageNum = ref(1)
const pageSize = 20
const total = ref(0)
const loading = ref(false)

async function load(reset = true) {
  if (loading.value) return
  loading.value = true
  error.value = ''
  try {
    if (reset) pageNum.value = 1
    const res = await getAlertList(pageNum.value, pageSize)
    const items = (res.records || []).map((i) => ({ ...i, expanded: false }))
    list.value = reset ? items : [...list.value, ...items]
    total.value = res.total ?? list.value.length
    if (!reset && items.length === 0) {
      uni.showToast({ title: '没有更多了', icon: 'none' })
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
    // 复审 M2-04：已有列表时的翻页失败原先静默（error 仅空态渲染），补 toast
    if (list.value.length) uni.showToast({ title: error.value, icon: 'none' })
  } finally {
    loading.value = false
  }
}

/** 触底翻页：加载成功后才递增页码（失败不漂移，重试不跳页漏数据） */
async function loadMore() {
  if (loading.value || list.value.length >= total.value) return
  const next = pageNum.value + 1
  const before = list.value.length
  loading.value = true
  try {
    const res = await getAlertList(next, pageSize)
    const items = (res.records || []).map((i) => ({ ...i, expanded: false }))
    list.value = [...list.value, ...items]
    total.value = res.total ?? list.value.length
    pageNum.value = next
    if (list.value.length === before) {
      uni.showToast({ title: '没有更多了', icon: 'none' })
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function levelClass(level: string): string {
  if (level === 'urgent') return 'l1'
  if (level === 'important') return 'l2'
  return 'l3'
}

function statusText(status: string): string {
  if (status === 'active') return '未处理'
  if (status === 'ack') return '已确认'
  return '已恢复'
}

/** 状态胶囊语义色：未处理=danger、已确认=warning、已恢复=success（与 Web 同映射） */
function statusChip(status: string): string {
  if (status === 'active') return 'danger'
  if (status === 'ack') return 'warning'
  return 'success'
}

function toggle(a: AlertVM) {
  a.expanded = !a.expanded
}

function openDevice(id: number) {
  uni.navigateTo({ url: `/pages/device/detail?id=${id}` })
}

async function onAck(a: AlertVM) {
  const ok = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '确认告警',
      content: '确认后该告警标记为已处理，继续？',
      success: (r) => resolve(r.confirm)
    })
  })
  if (!ok) return
  try {
    await ackAlert(a.id)
    a.status = 'ack'
    uni.showToast({ title: '已确认', icon: 'success' })
  } catch (e) {
    uni.showToast({ title: e instanceof Error ? e.message : '操作失败', icon: 'none' })
  }
}

/** 恢复告警（M2-17）：与 onAck 同构——确认弹窗门 + 成功后本地置态 + 防重由弹窗与状态可见性兜住 */
async function onRecover(a: AlertVM) {
  const ok = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '恢复告警',
      content: '确认将该告警标记为已恢复？恢复原因将记录为人工处理。',
      success: (r) => resolve(r.confirm)
    })
  })
  if (!ok) return
  try {
    await recoverAlert(a.id)
    a.status = 'recovered'
    uni.showToast({ title: '已恢复', icon: 'success' })
  } catch (e) {
    uni.showToast({ title: e instanceof Error ? e.message : '操作失败', icon: 'none' })
  }
}

/** 告警一键转运维工单（处理闭环从手机发起，处理在 Web 工单页跟进） */
async function onTransfer(a: AlertVM) {
  const ok = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '转工单',
      content: '将该告警转为运维工单？可在 Web 端运维工单页跟进处理。',
      success: (r) => resolve(r.confirm)
    })
  })
  if (!ok) return
  try {
    // M2-19：回带工单标识，闭环起点在手机上可追溯；长文案用 icon none 防截断
    const wo = await transferToWorkOrder(a.id)
    if (wo?.id) {
      uni.showToast({ title: `已生成工单 #${wo.id}`, icon: 'none' })
    } else {
      uni.showToast({ title: '已生成工单', icon: 'success' })
    }
  } catch (e) {
    uni.showToast({ title: e instanceof Error ? e.message : '操作失败', icon: 'none' })
  }
}

onMounted(() => {
  load(true)
})

// uni-app 页面级生命周期：下拉刷新 / 触底加载（@dcloudio/uni-app 钩子注册）
onPullDownRefresh(async () => {
  try {
    await load(true)
  } finally {
    uni.stopPullDownRefresh()
  }
})

onReachBottom(async () => {
  await loadMore()
})
</script>

<style scoped>
.alert-list {
  padding-bottom: 48rpx;
}

.alert-card {
  display: flex;
  flex-direction: column;
}

.dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  margin-right: 14rpx;
}

.mark-transfer {
  color: var(--warning, #ff9500);
  font-size: 24rpx;
  padding: 8rpx 0;
}

/* 恢复动作：success 语义色（与"已恢复"状态胶囊同映射） */
.mark-recover {
  color: var(--success-text, #1f8a45);
  font-size: 26rpx;
  font-weight: 500;
  margin-left: 16rpx;
  padding: 8rpx 0;
}

/* 级别点：urgent 红 / important 橙 / 提示 蓝 */
.dot.l1 {
  background: var(--danger);
  box-shadow: 0 0 0 6rpx rgba(255, 59, 48, 0.14);
}
.dot.l2 {
  background: var(--warning);
  box-shadow: 0 0 0 6rpx rgba(245, 158, 11, 0.16);
}
.dot.l3 {
  background: var(--brand);
  box-shadow: 0 0 0 6rpx rgba(0, 113, 227, 0.12);
}

.alert-title {
  font-size: 30rpx;
  font-weight: 600;
  color: var(--text-1);
}

.sub {
  margin-top: 14rpx;
  justify-content: space-between;
  align-items: flex-start;
}

.alert-msg {
  flex: 1;
  font-size: 26rpx;
  color: var(--text-2);
  line-height: 1.5;
  margin-right: 16rpx;
}

.detail {
  margin-top: 20rpx;
  padding-top: 20rpx;
  border-top: 1rpx dashed var(--hairline);
  display: flex;
  flex-direction: row;
  justify-content: space-between;
  align-items: center;
}

.detail-text {
  flex: 1;
  font-size: 26rpx;
  color: var(--text-3);
}

.mark-read {
  color: var(--brand);
  font-size: 26rpx;
  font-weight: 500;
  margin-left: 16rpx;
  padding: 8rpx 0;
}
</style>
