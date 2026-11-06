<template>
  <el-drawer
    :model-value="props.modelValue"
    :title="props.title"
    :size="props.size"
    :close-on-click-modal="false"
    :destroy-on-close="props.destroyOnClose"
    :append-to-body="props.appendToBody"
    class="form-drawer"
    :before-close="guardClose"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <div class="fd-body">
      <slot />
    </div>
    <template #footer>
      <!-- 默认脚手架：取消 + 主操作（提交中 loading）；需要额外按钮时用 footer 插槽覆盖 -->
      <slot name="footer">
        <el-button :disabled="props.loading" @click="emit('update:modelValue', false)">
          {{ props.cancelText }}
        </el-button>
        <el-button type="primary" :loading="props.loading" @click="emit('submit')">
          {{ props.confirmText }}
        </el-button>
      </slot>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
/**
 * 记录型表单的统一右侧抽屉（新增/编辑全站唯一的 CRUD 弹层形态）：
 * - 顶部标题 + 可滚动表单体 + 吸底操作条，替代各页散落的 el-dialog 表单壳；
 * - 点击遮罩不关闭（:close-on-click-modal=false），防止误触丢表单；
 * - destroy-on-close 默认开：每次打开重建表单，避免上一次编辑的脏状态残留；
 * - 工作台型界面（物模型/寄存器映射/费率明细等带表格的编辑器）不适用本组件，保留对话框。
 */
const props = withDefaults(
  defineProps<{
    /** 开关抽屉（v-model） */
    modelValue: boolean
    title: string
    /** 抽屉宽度（px）或百分比字符串 */
    size?: number | string
    /** 提交请求进行中：主按钮 loading 且不允许重入 */
    loading?: boolean
    confirmText?: string
    cancelText?: string
    destroyOnClose?: boolean
    appendToBody?: boolean
  }>(),
  {
    size: 480,
    loading: false,
    confirmText: '保存',
    cancelText: '取消',
    destroyOnClose: true,
    appendToBody: false
  }
)

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  submit: []
}>()

/** 提交请求进行中（props.loading）时拦截一切关闭途径（ESC / 右上角 × / 遮罩），
 * 防止请求失败后 destroy-on-close 把用户输入一并销毁（Opus 终审 P2） */
function guardClose(done: () => void) {
  if (!props.loading) done()
}
</script>

<style scoped>
.fd-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
</style>
