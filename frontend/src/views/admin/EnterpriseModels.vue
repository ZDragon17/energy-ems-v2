<template>
  <PageContainer>
    <template #title>企业领域模型</template>
    <template #description>按领域维护类型化对象、关系、规则和事件，用于资产拓扑、市场、财务、控制等模型配置</template>

    <el-tabs v-model="activeTab">
      <el-tab-pane label="领域字典" name="catalog">
        <div class="toolbar">
          <el-select v-model="catalogDomain" clearable placeholder="全部领域" style="width: 180px">
            <el-option v-for="domain in domains" :key="domain" :label="domain" :value="domain" />
          </el-select>
          <el-select v-model="catalogKind" clearable placeholder="全部类型" style="width: 160px">
            <el-option v-for="kind in kinds" :key="kind" :label="kind" :value="kind" />
          </el-select>
          <el-button @click="loadCatalog">刷新</el-button>
        </div>
        <el-table :data="catalog" v-loading="loading">
          <el-table-column prop="domain" label="领域" width="130" />
          <el-table-column prop="kind" label="类别" width="100" />
          <el-table-column prop="typeCode" label="类型" width="190" />
          <el-table-column prop="description" label="说明" min-width="360" show-overflow-tooltip />
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="领域对象" name="objects">
        <div class="toolbar">
          <el-input-number v-model="siteId" :min="1" controls-position="right" aria-label="站点ID" />
          <el-select v-model="objectDomain" clearable placeholder="领域" style="width: 160px">
            <el-option v-for="domain in domains" :key="domain" :label="domain" :value="domain" />
          </el-select>
          <el-button type="primary" @click="loadObjects">查询</el-button>
          <el-button @click="openObjectDialog()">新建对象</el-button>
        </div>
        <el-table :data="objects" v-loading="loading">
          <el-table-column prop="id" label="ID" width="80" />
          <el-table-column prop="domain" label="领域" width="120" />
          <el-table-column prop="objectType" label="类型" width="150" />
          <el-table-column prop="code" label="编码" width="180" />
          <el-table-column prop="name" label="名称" min-width="180" />
          <el-table-column prop="version" label="版本" width="80" />
          <el-table-column label="操作" width="140" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" @click="openObjectDialog(row)">编辑</el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-model:current-page="objectPage"
          v-model:page-size="objectPageSize"
          :total="objectTotal"
          :page-sizes="[20, 50, 100]"
          layout="total, sizes, prev, pager, next"
          class="pager"
          @current-change="loadObjects"
          @size-change="loadObjects"
        />
      </el-tab-pane>
    </el-tabs>

    <FormDrawer v-model="objectDialog" title="领域对象" :loading="saving" @submit="saveObject">
      <el-form :model="objectForm" label-position="top">
        <el-form-item label="站点ID" required><el-input-number v-model="objectForm.siteId" :min="1" style="width: 100%" /></el-form-item>
        <el-form-item label="领域" required>
          <el-select v-model="objectForm.domain" @change="objectForm.objectType = ''">
            <el-option v-for="domain in domains" :key="domain" :label="domain" :value="domain" />
          </el-select>
        </el-form-item>
        <el-form-item label="类型" required>
          <el-select v-model="objectForm.objectType">
            <el-option v-for="item in objectTypes" :key="item.typeCode" :label="item.typeCode" :value="item.typeCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="编码" required><el-input v-model="objectForm.code" /></el-form-item>
        <el-form-item label="名称" required><el-input v-model="objectForm.name" /></el-form-item>
        <el-form-item label="属性 JSON" required>
          <el-input v-model="objectAttributes" type="textarea" :rows="10" />
        </el-form-item>
      </el-form>
    </FormDrawer>
  </PageContainer>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageContainer from '@/components/PageContainer.vue'
import FormDrawer from '@/components/FormDrawer.vue'
import {
  listDomainCatalog,
  listDomainObjects,
  saveDomainObject,
  type DomainObject,
  type DomainTypeCatalogItem
} from '@/api/enterprise'

const domains = ['asset', 'market', 'finance', 'control', 'ota', 'data_quality', 'energy', 'ai', 'integration']
const kinds = ['object', 'relation', 'rule', 'event']
const activeTab = ref('catalog')
const loading = ref(false)
const saving = ref(false)
const catalog = ref<DomainTypeCatalogItem[]>([])
const catalogDomain = ref('')
const catalogKind = ref('')
const objects = ref<DomainObject[]>([])
const objectPage = ref(1)
const objectPageSize = ref(20)
const objectTotal = ref(0)
const siteId = ref(1)
const objectDomain = ref('asset')
const objectDialog = ref(false)
const objectAttributes = ref('{}')
const objectForm = reactive<DomainObject>({
  siteId: 1,
  domain: 'asset',
  objectType: '',
  code: '',
  name: '',
  attributes: {}
})

const objectTypes = computed(() => catalog.value.filter(
  item => item.kind === 'object' && item.domain === objectForm.domain
))

async function loadCatalog() {
  loading.value = true
  try {
    catalog.value = await listDomainCatalog(catalogDomain.value || undefined, catalogKind.value || undefined)
  } finally {
    loading.value = false
  }
}

async function loadObjects() {
  loading.value = true
  try {
    const result = await listDomainObjects({
      siteId: siteId.value,
      domain: objectDomain.value || undefined,
      page: objectPage.value,
      size: objectPageSize.value
    })
    objects.value = result.records
    objectTotal.value = result.total
  } finally {
    loading.value = false
  }
}

function openObjectDialog(row?: DomainObject) {
  Object.assign(objectForm, row ?? {
    id: undefined,
    siteId: siteId.value,
    domain: objectDomain.value || 'asset',
    objectType: '',
    code: '',
    name: '',
    attributes: {}
  })
  objectAttributes.value = JSON.stringify(objectForm.attributes ?? {}, null, 2)
  objectDialog.value = true
}

async function saveObject() {
  try {
    objectForm.attributes = JSON.parse(objectAttributes.value)
  } catch {
    ElMessage.warning('属性 JSON 格式错误')
    return
  }
  saving.value = true
  try {
    await saveDomainObject({ ...objectForm }, objectForm.version)
    ElMessage.success('已保存')
    objectDialog.value = false
    await loadObjects()
  } finally {
    saving.value = false
  }
}

onMounted(loadCatalog)
</script>

<style scoped>
.pager {
  margin-top: 12px;
  justify-content: flex-end;
}
</style>
