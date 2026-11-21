<template>
  <div class="pro-table">
    <!-- 筛选区：search 插槽内容变化时由页面显式调 refresh() -->
    <div v-if="$slots.search" class="pt-search">
      <slot name="search" />
    </div>

    <!-- 工具栏 -->
    <div v-if="$slots.toolbar" class="pt-toolbar">
      <slot name="toolbar" />
    </div>

    <el-table
      v-loading="loading"
      :data="rows"
      border
      stripe
      :empty-text="error ? '加载失败' : emptyText"
      @sort-change="onSortChange"
      @selection-change="(rows: unknown[]) => emit('selection-change', rows)"
    >
      <slot />
      <template #empty>
        <el-empty :image-size="64" :description="error || (noSite ? '你的账号还没有可访问的站点，请联系管理员在「用户站点绑定」中绑定' : emptyText)">
          <el-button v-if="error" size="small" type="primary" @click="refresh">重试</el-button>
        </el-empty>
      </template>
    </el-table>

    <div class="pt-pager">
      <el-pagination
        v-model:current-page="page"
        v-model:page-size="pageSize"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next, jumper"
        background
        @size-change="refresh"
        @current-change="load"
      />
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useUserStore } from '@/stores/user'

/** 多选批量操作：行 selection 变化透传给页面（type="selection" 列由页面自行声明） */
const emit = defineEmits<{ 'selection-change': [rows: unknown[]] }>()

/**
 * 列表页标准骨架（B 类单薄问题的核心解法）：
 * 筛选插槽 + 工具栏插槽 + 表格 + 分页 + loading/error/empty 三态 + 排序。
 * loader 由页面传入：`(params) => Promise<{records?: T[]; list?: T[]; total?: number}>`，
 * params 已带 page/size（页码从 1 起），页面对 records/list 双风格无感。
 */
const props = withDefaults(
  defineProps<{
    loader: (params: { page: number; size: number }) => Promise<{
      records?: unknown[]
      list?: unknown[]
      total?: number
    }>
    /** 空列表引导文案（建议写清「缺什么 + 该做什么」，默认「暂无数据」） */
    emptyText?: string
    /** 首次加载是否自动执行（含依赖外部筛选初始值时置 false，由页面调 refresh） */
    immediate?: boolean
    defaultPageSize?: number
  }>(),
  { immediate: true, defaultPageSize: 10, emptyText: '暂无数据' }
)

const rows = ref<unknown[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(props.defaultPageSize)
const loading = ref(false)
const error = ref('')
// 无站点权限（visibleSiteIds 空集）：空态引导改说「绑定站点」而不是「暂无数据」
const userStore = useUserStore()
const noSite = computed(() => {
  const ids = userStore.userInfo.visibleSiteIds
  return Array.isArray(ids) && ids.length === 0
})

// 复审 F-2：序号守卫——筛选+翻页连点时「后发先至」，慢响应不覆盖新结果
let loadSeq = 0

async function load() {
  const mine = ++loadSeq
  loading.value = true
  error.value = ''
  try {
    const res = await props.loader({ page: page.value, size: pageSize.value })
    if (mine !== loadSeq) return
    rows.value = (res.records ?? res.list ?? []) as unknown[]
    total.value = res.total ?? rows.value.length
  } catch (e) {
    if (mine !== loadSeq) return
    error.value = e instanceof Error ? e.message : '加载失败'
    rows.value = []
  } finally {
    if (mine === loadSeq) loading.value = false
  }
}

/** 回第一页重查（筛选条件变化时用） */
function refresh() {
  page.value = 1
  void load()
}

function onSortChange({ prop, order }: { prop: string; order: string | null }) {
  // 排序仅翻传后端参数位（本项目列表接口暂不接 sort，前端本地有序即可）
  void prop
  void order
}

onMounted(() => {
  if (props.immediate) void load()
})

defineExpose({ refresh, reload: load })
</script>

<style scoped>
.pro-table {
  background: var(--bg-card);
  border: 1px solid var(--border-base);
  border-radius: var(--radius-card);
  box-shadow: var(--card-shadow);
  padding: 16px 16px 20px;
}
.pt-search {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}
.pt-search:empty {
  display: none;
}
.pt-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 14px;
}
.pt-pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
