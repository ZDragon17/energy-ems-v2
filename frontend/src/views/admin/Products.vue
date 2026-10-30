<template>
  <el-card>
    <div class="toolbar">
      <span class="title">产品模板与物模型</span>
      <el-button type="primary" :icon="Refresh" @click="load">刷新</el-button>
    </div>

    <el-table v-loading="loading" :data="products" border>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="name" label="产品名称" min-width="140" />
      <el-table-column prop="category" label="品类" width="110" />
      <el-table-column prop="manufacturer" label="厂商" min-width="120" />
      <el-table-column prop="model" label="型号" min-width="120" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">
            {{ row.status === 1 ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openThingModel(row)">物模型</el-button>
          <el-button link type="primary" @click="openRegisterMap(row)">寄存器映射</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 物模型编辑与版本历史 -->
    <el-dialog v-model="modelVisible" :title="`物模型 - ${current?.name ?? ''}`" width="760px" top="6vh">
      <el-input
        v-model="modelJson"
        type="textarea"
        :rows="14"
        placeholder='{"properties":[{"metric":"activePower","name":"有功功率","dataType":"double"}], "functions":[], "events":[]}'
        spellcheck="false"
      />
      <div class="model-actions">
        <el-checkbox v-model="force">强制发布（存在不兼容变更时）</el-checkbox>
        <el-button @click="doValidate">校验</el-button>
        <el-button type="primary" :loading="publishing" @click="doPublish">发布新版本</el-button>
      </div>
      <el-table :data="versions" size="small" border max-height="240">
        <el-table-column prop="versionNo" label="版本" width="70" />
        <el-table-column prop="createTime" label="发布时间" width="170">
          <template #default="{ row }">
            {{ (row.createTime || '').replace('T', ' ').slice(0, 19) }}
          </template>
        </el-table-column>
        <el-table-column prop="compatNote" label="兼容性说明" min-width="220">
          <template #default="{ row }">
            {{ row.compatNote || '兼容发布' }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" @click="modelJson = row.modelJson">载入</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>

    <!-- 寄存器映射编辑 -->
    <el-dialog v-model="mapVisible" :title="`寄存器映射 - ${current?.name ?? ''}`" width="720px" top="6vh">
      <el-table :data="registers" size="small" border>
        <el-table-column label="指标名" min-width="140">
          <template #default="{ row }">
            <el-input v-model="row.metric" placeholder="如 activePower" />
          </template>
        </el-table-column>
        <el-table-column label="寄存器地址" width="150">
          <template #default="{ row }">
            <el-input-number v-model="row.registerAddr" :min="1" :max="65535" controls-position="right" style="width: 120px" />
          </template>
        </el-table-column>
        <el-table-column label="类型" width="130">
          <template #default="{ row }">
            <el-select v-model="row.registerType" style="width: 110px">
              <el-option label="holding" value="holding" />
              <el-option label="input" value="input" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="缩放(10^-n)" width="130">
          <template #default="{ row }">
            <el-input-number v-model="row.scale" :min="0" :max="6" controls-position="right" style="width: 110px" />
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80">
          <template #default="{ $index }">
            <el-button link type="danger" @click="registers.splice($index, 1)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="model-actions">
        <el-button @click="registers.push({ metric: '', registerAddr: 40001, registerType: 'holding', scale: 2 })">
          添加映射
        </el-button>
        <el-button type="primary" :loading="savingMap" @click="doSaveRegisterMap">保存映射</el-button>
      </div>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import {
  getRegisterMap,
  listProducts,
  listThingModelVersions,
  publishThingModel,
  saveRegisterMap,
  validateThingModel,
  type ProductTemplate,
  type RegisterMap,
  type ThingModelVersion
} from '@/api/product'

const loading = ref(false)
const products = ref<ProductTemplate[]>([])
const current = ref<ProductTemplate | null>(null)

const modelVisible = ref(false)
const modelJson = ref('')
const force = ref(false)
const publishing = ref(false)
const versions = ref<ThingModelVersion[]>([])

const mapVisible = ref(false)
const registers = ref<RegisterMap[]>([])
const savingMap = ref(false)

onMounted(load)

async function load() {
  loading.value = true
  try {
    products.value = (await listProducts()) || []
  } finally {
    loading.value = false
  }
}

async function openThingModel(row: ProductTemplate) {
  current.value = row
  modelVisible.value = true
  modelJson.value = row.thingModelJson || ''
  versions.value = (await listThingModelVersions(row.id)) || []
}

async function doValidate() {
  if (!current.value) return
  await validateThingModel(current.value.id, modelJson.value)
  ElMessage.success('物模型结构校验通过')
}

async function doPublish() {
  if (!current.value) return
  publishing.value = true
  try {
    await publishThingModel(current.value.id, { modelJson: modelJson.value, force: force.value })
    ElMessage.success('发布成功')
    versions.value = (await listThingModelVersions(current.value.id)) || []
  } finally {
    publishing.value = false
  }
}

async function openRegisterMap(row: ProductTemplate) {
  current.value = row
  mapVisible.value = true
  registers.value = (await getRegisterMap(row.id)) || []
}

async function doSaveRegisterMap() {
  if (!current.value) return
  const bad = registers.value.find((r) => !r.metric.trim())
  if (bad) {
    ElMessage.warning('指标名不能为空')
    return
  }
  savingMap.value = true
  try {
    registers.value = (await saveRegisterMap(current.value.id, registers.value)) || []
    ElMessage.success('寄存器映射已保存（5 分钟内生效到设备解码）')
  } finally {
    savingMap.value = false
  }
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.title {
  font-size: 16px;
  font-weight: 600;
}
.model-actions {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 0;
}
</style>
