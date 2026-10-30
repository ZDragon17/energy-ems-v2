<template>
  <el-card shadow="never">
    <template #header>设备接入向导</template>

    <el-steps :active="step" finish-status="success" align-center style="margin-bottom: 24px">
      <el-step title="选择站点" />
      <el-step title="选择产品类型" />
      <el-step title="填写设备信息" />
    </el-steps>

    <div v-if="step === 0" style="max-width: 480px; margin: 0 auto">
      <el-form label-width="100px">
        <el-form-item label="所属站点" required>
          <el-select v-model="form.siteId" placeholder="请选择站点" style="width: 100%">
            <el-option v-for="s in sites" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <div style="text-align: right">
        <el-button type="primary" :disabled="!form.siteId" @click="step = 1">下一步</el-button>
      </div>
    </div>

    <div v-else-if="step === 1">
      <el-radio-group v-model="form.category" style="width: 100%">
        <el-row :gutter="16">
          <el-col :span="6" v-for="p in products" :key="p.value">
            <el-card shadow="hover" :class="['prod-card', { active: form.category === p.value }]" @click="form.category = p.value">
              <div class="prod-name">{{ p.label }}</div>
              <div class="prod-desc">{{ p.desc }}</div>
            </el-card>
          </el-col>
        </el-row>
      </el-radio-group>
      <div style="text-align: right; margin-top: 16px">
        <el-button @click="step = 0">上一步</el-button>
        <el-button type="primary" :disabled="!form.category" @click="step = 2">下一步</el-button>
      </div>
    </div>

    <div v-else-if="step === 2" style="max-width: 560px; margin: 0 auto">
      <el-form label-width="100px">
        <el-form-item label="设备 SN" required>
          <el-input v-model="form.sn" placeholder="如 SN-2026-0001" />
        </el-form-item>
        <el-form-item label="设备名称" required>
          <el-input v-model="form.name" placeholder="如 1# 充电桩" />
        </el-form-item>
        <el-form-item label="通信协议" required>
          <el-radio-group v-model="form.protocol">
            <el-radio value="modbus">Modbus</el-radio>
            <el-radio value="mqtt">MQTT</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <div style="text-align: right">
        <el-button @click="step = 1">上一步</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">提交接入</el-button>
      </div>
    </div>

    <div v-else style="text-align: center; padding: 40px 0">
      <el-result icon="success" title="接入成功" sub-title="设备已提交，请前往设备列表查看">
        <template #extra>
          <el-button type="primary" @click="goDevices">前往设备列表</el-button>
        </template>
      </el-result>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import request from '@/api/request'
import { listSites, type Site } from '@/api/site'

const router = useRouter()
const step = ref(0)
const submitting = ref(false)
const sites = ref<Site[]>([])

// 产品类型与后端设备分类字典对齐，value 必须是字面量联合而非 string
type DeviceCategory = 'pcs' | 'inverter' | 'meter' | 'charger'

const products: Array<{ value: DeviceCategory; label: string; desc: string }> = [
  { value: 'pcs', label: 'PCS', desc: '储能变流器' },
  { value: 'inverter', label: 'Inverter', desc: '光伏逆变器' },
  { value: 'meter', label: 'Meter', desc: '电表' },
  { value: 'charger', label: 'Charger', desc: '充电桩' }
]

const form = reactive({
  siteId: undefined as number | undefined,
  category: '' as DeviceCategory | '',
  sn: '',
  name: '',
  protocol: 'modbus' as 'modbus' | 'mqtt'
})

onMounted(async () => {
  try {
    const r = await listSites({ pageNum: 1, pageSize: 100 })
    // 后端 MyBatis-Plus Page 序列化为 records（E2E 发现，原只读 list 恒空）
    const rows = (r as unknown as { records?: typeof sites.value })?.records || r?.list || []
    sites.value = rows
  } catch {
    /* ignore */
  }
})

async function submit() {
  if (!form.sn || !form.name) {
    ElMessage.warning('请填写设备 SN 与名称')
    return
  }
  submitting.value = true
  try {
    await request.post('/devices', {
      siteId: form.siteId,
      category: form.category,
      sn: form.sn,
      name: form.name,
      protocol: form.protocol
    })
    ElMessage.success('设备接入成功')
    step.value = 3
  } catch {
    /* error shown by interceptor */
  } finally {
    submitting.value = false
  }
}

function goDevices() {
  router.push('/admin/devices')
}
</script>

<style scoped>
.prod-card { cursor: pointer; text-align: center; transition: all 0.2s; }
.prod-card.active { border: 2px solid #409eff; }
.prod-name { font-size: 15px; font-weight: 600; margin-bottom: 6px; }
.prod-desc { color: #909399; font-size: 12px; }
</style>
