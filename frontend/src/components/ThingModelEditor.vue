<template>
  <div class="tm-editor">
    <div class="tm-toolbar">
      <el-radio-group v-model="mode" size="small">
        <el-radio-button value="visual">可视化</el-radio-button>
        <el-radio-button value="json">JSON</el-radio-button>
      </el-radio-group>
      <span class="tm-hint">
        {{ readonly ? '只读快照，不可编辑' : '编辑保存为草稿，点击「发布新版本」后才会生效' }}
      </span>
    </div>

    <template v-if="mode === 'visual'">
      <!-- 空态引导：从品类模板一键开始 -->
      <div v-if="!readonly && isEmpty" class="tm-empty">
        <p>该产品还没有物模型。可以从品类模板一键开始，或在下方标签页手动新增。</p>
        <div class="tm-empty-actions">
          <el-button v-for="t in CATEGORY_TEMPLATES" :key="t.category" size="small" @click="applyTemplate(t)">
            {{ t.label }}
          </el-button>
        </div>
      </div>

      <el-tabs v-model="activeTab">
        <!-- 属性：设备上报的测量指标 -->
        <el-tab-pane label="属性" name="properties">
          <div class="tm-pane-head">
            <span class="tm-pane-desc">设备上报的测量指标，寄存器映射按标识码（metric）对齐</span>
            <el-button v-if="!readonly" size="small" type="primary" plain @click="addProperty">新增属性</el-button>
          </div>
          <el-table :data="model.properties" size="small" border>
            <el-table-column label="标识码" width="170" :class-name="metricCellClass">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.metric }}</span>
                <el-input v-else v-model="row.metric" placeholder="如 activePower" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="名称" width="140">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.name }}</span>
                <el-input v-else v-model="row.name" placeholder="如 有功功率" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="单位" width="100">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.unit || '-' }}</span>
                <el-input v-else v-model="row.unit" placeholder="如 kW" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="数据类型" width="120">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ dataTypeLabel(row.dataType) }}</span>
                <el-select v-else v-model="row.dataType" placeholder="请选择" @change="flush">
                  <el-option v-for="t in DATA_TYPES" :key="t" :label="DATA_TYPE_LABELS[t]" :value="t" />
                </el-select>
              </template>
            </el-table-column>
            <el-table-column label="枚举值" min-width="170">
              <template #default="{ row }">
                <template v-if="row.dataType === 'enum'">
                  <span v-if="readonly" class="tm-cell-text">{{ row.enums.join('、') || '-' }}</span>
                  <el-select
                    v-else
                    v-model="row.enums"
                    multiple
                    filterable
                    allow-create
                    default-first-option
                    placeholder="输入值后回车"
                    style="width: 100%"
                    @change="flush"
                  />
                </template>
              </template>
            </el-table-column>
            <el-table-column v-if="!readonly" label="操作" width="170" fixed="right">
              <template #default="{ $index }">
                <el-button link type="primary" size="small" :disabled="$index === 0" @click="move(model.properties, $index, -1)">
                  上移
                </el-button>
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="$index === model.properties.length - 1"
                  @click="move(model.properties, $index, 1)"
                >
                  下移
                </el-button>
                <el-button link type="danger" size="small" @click="removeAt(model.properties, $index)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 功能：可下发的控制指令 -->
        <el-tab-pane label="功能" name="functions">
          <div class="tm-pane-head">
            <span class="tm-pane-desc">可向设备下发的控制指令（当前无运行时消费方，仅做建模管理）</span>
            <el-button v-if="!readonly" size="small" type="primary" plain @click="addFunction">新增功能</el-button>
          </div>
          <el-table :data="model.functions" size="small" border>
            <el-table-column label="标识码" width="170" :class-name="funcCellClass">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.code }}</span>
                <el-input v-else v-model="row.code" placeholder="如 charge" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="名称" width="160">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.name }}</span>
                <el-input v-else v-model="row.name" placeholder="如 远程充电" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="参数" min-width="200">
              <template #default="{ row, $index }">
                <span class="tm-cell-text">{{ paramsText(row.params) }}</span>
                <el-button v-if="!readonly" link type="primary" size="small" @click="openParams($index)">编辑参数</el-button>
              </template>
            </el-table-column>
            <el-table-column v-if="!readonly" label="操作" width="170" fixed="right">
              <template #default="{ $index }">
                <el-button link type="primary" size="small" :disabled="$index === 0" @click="move(model.functions, $index, -1)">
                  上移
                </el-button>
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="$index === model.functions.length - 1"
                  @click="move(model.functions, $index, 1)"
                >
                  下移
                </el-button>
                <el-button link type="danger" size="small" @click="removeAt(model.functions, $index)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>

        <!-- 事件：设备主动上报告警/状态 -->
        <el-tab-pane label="事件" name="events">
          <div class="tm-pane-head">
            <span class="tm-pane-desc">设备主动上报的事件（当前无运行时消费方，仅做建模管理）</span>
            <el-button v-if="!readonly" size="small" type="primary" plain @click="addEvent">新增事件</el-button>
          </div>
          <el-table :data="model.events" size="small" border>
            <el-table-column label="标识码" width="170" :class-name="eventCellClass">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.type }}</span>
                <el-input v-else v-model="row.type" placeholder="如 highTemp" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="名称" width="160">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ row.name }}</span>
                <el-input v-else v-model="row.name" placeholder="如 高温告警" @change="flush" />
              </template>
            </el-table-column>
            <el-table-column label="级别" width="140">
              <template #default="{ row }">
                <span v-if="readonly" class="tm-cell-text">{{ levelLabel(row.level) }}</span>
                <el-select v-else v-model="row.level" placeholder="请选择" @change="flush">
                  <el-option v-for="lv in EVENT_LEVELS" :key="lv" :label="EVENT_LEVEL_LABELS[lv]" :value="lv" />
                </el-select>
              </template>
            </el-table-column>
            <el-table-column v-if="!readonly" label="操作" width="170" fixed="right">
              <template #default="{ $index }">
                <el-button link type="primary" size="small" :disabled="$index === 0" @click="move(model.events, $index, -1)">
                  上移
                </el-button>
                <el-button
                  link
                  type="primary"
                  size="small"
                  :disabled="$index === model.events.length - 1"
                  @click="move(model.events, $index, 1)"
                >
                  下移
                </el-button>
                <el-button link type="danger" size="small" @click="removeAt(model.events, $index)">删除</el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </template>

    <template v-else>
      <pre v-if="readonly" class="tm-json-pre">{{ jsonText }}</pre>
      <el-input v-else v-model="jsonText" type="textarea" :rows="16" spellcheck="false" class="tm-json-textarea" />
    </template>

    <!-- 功能参数编辑（嵌套弹窗须 append-to-body） -->
    <el-dialog v-model="paramsDlg.visible" title="编辑功能参数" width="520px" append-to-body>
      <el-table :data="paramsDlg.rows" size="small" border>
        <el-table-column label="参数标识码" min-width="150">
          <template #default="{ row }">
            <el-input v-model="row.code" placeholder="如 power" />
          </template>
        </el-table-column>
        <el-table-column label="参数类型" width="150">
          <template #default="{ row }">
            <el-select v-model="row.type">
              <el-option label="数值" value="number" />
              <el-option label="字符串" value="string" />
              <el-option label="布尔" value="boolean" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ $index }">
            <el-button link type="danger" size="small" @click="paramsDlg.rows.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="tm-params-foot">
        <el-button size="small" @click="paramsDlg.rows.push({ code: '', type: 'number' })">新增参数</el-button>
      </div>
      <template #footer>
        <el-button @click="paramsDlg.visible = false">取消</el-button>
        <el-button type="primary" @click="saveParams">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  CATEGORY_TEMPLATES,
  DATA_TYPES,
  DATA_TYPE_LABELS,
  EVENT_LEVELS,
  EVENT_LEVEL_LABELS,
  isValidIdent,
  parseThingModel,
  serializeThingModel,
  type CategoryTemplate,
  type TmParam,
  type TmProperty
} from '@/utils/thingModel'

const props = defineProps<{ modelValue: string; readonly?: boolean }>()
const emit = defineEmits<{ (e: 'update:modelValue', v: string): void }>()

const mode = ref<'visual' | 'json'>('visual')
const activeTab = ref<'properties' | 'functions' | 'events'>('properties')

const initial = parseThingModel(props.modelValue)
const model = ref(initial.ok ? initial.model : { properties: [], functions: [], events: [] })
const jsonText = ref(props.modelValue)
/** 最近一次对外 emit 的内容，用于识别父层的外部赋值（模板填充/载入版本） */
const lastEmitted = ref(props.modelValue)

watch(
  () => props.modelValue,
  (v) => {
    if (v === lastEmitted.value) return
    const r = parseThingModel(v)
    if (!r.ok) return
    model.value = r.model
    jsonText.value = v
    lastEmitted.value = v
  }
)

/** 表格 → JSON：结构或字段变化后统一走这里同步出去 */
function flush() {
  const json = serializeThingModel(model.value)
  jsonText.value = json
  lastEmitted.value = json
  emit('update:modelValue', json)
}

/** 可视化 / JSON 双向同步：JSON 转可视化时解析失败则阻止切换并提示行号 */
/** 拦回标记：解析失败被弹回 JSON 模式时置位，避免拦回触发的 watch 把用户手编的 JSON 覆写成旧模型（复审 P1-1） */
let revertToJson = false
watch(mode, (m) => {
  if (m === 'json') {
    if (!revertToJson) {
      jsonText.value = serializeThingModel(model.value)
    }
    revertToJson = false
    return
  }
  const r = parseThingModel(jsonText.value)
  if (!r.ok) {
    ElMessage.error(`JSON 第 ${r.line ?? '?'} 行解析失败：${brief(r.message)}`)
    revertToJson = true
    mode.value = 'json'
    return
  }
  model.value = r.model
  flush()
})

function brief(msg: string): string {
  return msg.length > 80 ? `${msg.slice(0, 80)}…` : msg
}

const isEmpty = computed(
  () => !model.value.properties.length && !model.value.functions.length && !model.value.events.length
)

/** 父层在发布/校验前调用：取当前草稿的合法 JSON，非法时提示并返回 null */
function getJson(): string | null {
  if (mode.value === 'json') {
    const r = parseThingModel(jsonText.value)
    if (!r.ok) {
      ElMessage.error(`JSON 第 ${r.line ?? '?'} 行解析失败：${brief(r.message)}`)
      return null
    }
    model.value = r.model
  }
  const json = serializeThingModel(model.value)
  jsonText.value = json
  lastEmitted.value = json
  emit('update:modelValue', json)
  return json
}

defineExpose({ getJson })

function applyTemplate(t: CategoryTemplate) {
  const r = parseThingModel(serializeThingModel(t.model))
  if (r.ok) model.value = r.model
  flush()
}

function addProperty() {
  model.value.properties.push({ metric: '', name: '', unit: '', dataType: '', enums: [] })
}

function addFunction() {
  model.value.functions.push({ code: '', name: '', params: [] })
}

function addEvent() {
  model.value.events.push({ type: '', name: '', level: 'info' })
}

function move<T>(list: T[], index: number, delta: number) {
  const target = index + delta
  if (target < 0 || target >= list.length) return
  const [item] = list.splice(index, 1)
  list.splice(target, 0, item)
  flush()
}

function removeAt<T>(list: T[], index: number) {
  list.splice(index, 1)
  flush()
}

function dataTypeLabel(v: string): string {
  return DATA_TYPE_LABELS[v] ?? v
}

function levelLabel(v: string): string {
  return EVENT_LEVEL_LABELS[v] ?? v
}

function paramsText(params: TmParam[]): string {
  return params.length ? params.map((p) => `${p.code}:${p.type}`).join('、') : '无参数'
}

/** 标识码实时校验（空/格式错/重复标红），发布前的完整校验在页面层做 */
function identIssues(ids: string[]): Set<string> {
  const bad = new Set<string>()
  const counts = new Map<string, number>()
  for (const id of ids) {
    if (!id || !isValidIdent(id)) bad.add(id)
    else counts.set(id, (counts.get(id) ?? 0) + 1)
  }
  for (const [id, n] of counts) if (n > 1) bad.add(id)
  return bad
}

const propIssues = computed(() => identIssues(model.value.properties.map((p) => p.metric)))
const funcIssues = computed(() => identIssues(model.value.functions.map((f) => f.code)))
const eventIssues = computed(() => identIssues(model.value.events.map((e) => e.type)))

const metricCellClass = ({ row }: { row: TmProperty }) => (propIssues.value.has(row.metric) ? 'tm-cell-invalid' : '')
const funcCellClass = ({ row }: { row: { code: string } }) => (funcIssues.value.has(row.code) ? 'tm-cell-invalid' : '')
const eventCellClass = ({ row }: { row: { type: string } }) => (eventIssues.value.has(row.type) ? 'tm-cell-invalid' : '')

const paramsDlg = ref<{ visible: boolean; index: number; rows: TmParam[] }>({ visible: false, index: -1, rows: [] })

function openParams(index: number) {
  const f = model.value.functions[index]
  if (!f) return
  paramsDlg.value = { visible: true, index, rows: f.params.map((p) => ({ ...p })) }
}

function saveParams() {
  const f = model.value.functions[paramsDlg.value.index]
  if (f) f.params = paramsDlg.value.rows.filter((p) => p.code.trim())
  paramsDlg.value.visible = false
  flush()
}
</script>

<style scoped>
.tm-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.tm-hint {
  font-size: 12px;
  color: var(--text-secondary);
}
.tm-empty {
  padding: 16px;
  border: 1px dashed var(--border-base);
  border-radius: var(--card-radius);
  margin-bottom: 4px;
}
.tm-empty p {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--text-secondary);
}
.tm-empty-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.tm-pane-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.tm-pane-desc {
  font-size: 12px;
  color: var(--text-muted);
}
.tm-cell-text {
  color: var(--text-primary);
  font-size: 13px;
  margin-right: 8px;
}
.tm-cell-invalid :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 1px var(--danger-500) inset;
}
.tm-json-textarea :deep(.el-textarea__inner) {
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
}
.tm-json-pre {
  margin: 0;
  padding: 12px;
  max-height: 420px;
  overflow: auto;
  background: var(--bg-hover);
  border: 1px solid var(--border-base);
  border-radius: var(--card-radius);
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 12px;
  color: var(--text-primary);
  white-space: pre-wrap;
}
.tm-params-foot {
  margin-top: 8px;
}
</style>

