<template>
  <div class="memory-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">记忆路由</h1>
        <div class="page-sub">按部门与数据敏感等级分发至独立记忆后端，默认拒绝越权跨区读取</div>
      </div>
      <div class="head-btns">
        <button type="button" class="glass-btn" :disabled="loading" @click="loadAll">刷新</button>
        <button
          v-if="auth.isOrgAdmin"
          type="button"
          class="glass-btn glass-btn-primary"
          @click="createOpen = true"
        >
          新建策略
        </button>
      </div>
    </div>

    <section class="glass-panel table-card">
      <div class="card-title-row">
        <div class="card-title">路由策略列表</div>
        <span class="pill pill-neutral mono">{{ policies.length }} 条</span>
      </div>

      <div class="spatial-table">
        <a-table
          :data-source="policies"
          :columns="columns"
          row-key="id"
          :loading="loading"
          :pagination="false"
          size="middle"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'policyCode'">
              <div class="policy-code-cell">
                <span class="mono strong-text">{{ record.policyCode }}</span>
                <span v-if="record.description" class="cell-desc">{{ record.description }}</span>
              </div>
            </template>

            <template v-else-if="column.key === 'deptId'">
              <span :class="['pill mono', record.deptId === '*' ? 'pill-neutral' : (record.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt')]">
                {{ record.deptId === '*' ? '全部部门 (*)' : record.deptId }}
              </span>
            </template>

            <template v-else-if="column.key === 'sensitivityLevel'">
              <span :class="['pill mono', sensitivityClass(record.sensitivityLevel)]">
                {{ record.sensitivityLevel }}
              </span>
            </template>

            <template v-else-if="column.key === 'providerType'">
              <span class="pill pill-cobalt mono">{{ record.providerType }}</span>
            </template>

            <template v-else-if="column.key === 'namespace'">
              <div class="ns-cell mono">
                <div>{{ record.namespace }}</div>
                <div v-if="record.endpointUrl" class="cell-desc">{{ record.endpointUrl }}</div>
              </div>
            </template>

            <template v-else-if="column.key === 'crossZone'">
              <span :class="['pill', record.allowCrossZoneRead ? 'pill-amber' : 'pill-mint']">
                {{ record.allowCrossZoneRead ? '允许只读' : '严格隔离' }}
              </span>
            </template>

            <template v-else-if="column.key === 'enabled'">
              <span :class="['pill', record.enabled ? 'pill-mint' : 'pill-neutral']">
                {{ record.enabled ? '启用' : '停用' }}
              </span>
            </template>

            <template v-else-if="column.key === 'actions' && auth.isOrgAdmin">
              <div class="row-actions">
                <button type="button" class="glass-btn" @click="toggleField(record, 'enabled')">
                  {{ record.enabled ? '停用' : '启用' }}
                </button>
                <button type="button" class="glass-btn" @click="toggleField(record, 'allowCrossZoneRead')">
                  {{ record.allowCrossZoneRead ? '收紧隔离' : '放开只读' }}
                </button>
                <button type="button" class="glass-btn glass-btn-danger" @click="removePolicy(record.id)">
                  删除
                </button>
              </div>
            </template>
          </template>
        </a-table>
      </div>
    </section>

    <section class="glass-panel sim-card">
      <div class="card-title-row">
        <div>
          <div class="card-title">路由模拟验证</div>
          <div class="sim-sub">预览网关将注入的记忆路由头，或验证跨区越权时的 Fail-Closed 拦截</div>
        </div>
      </div>

      <div class="sim-controls">
        <a-select v-model:value="simForm.profileId" placeholder="选择实例" style="min-width: 200px">
          <a-select-option v-for="p in profiles" :key="p.id" :value="p.id">
            {{ p.deptName }} ({{ p.profileCode }})
          </a-select-option>
        </a-select>
        <a-select v-model:value="simForm.sensitivityLevel" style="min-width: 150px">
          <a-select-option v-for="lvl in sensitivityLevels" :key="lvl" :value="lvl">
            {{ lvl }}
          </a-select-option>
        </a-select>
        <a-input
          v-model:value="simForm.targetZone"
          placeholder="可选目标跨区（例如 rnd 或 acme/shared/public）"
          style="max-width: 300px"
        />
        <button type="button" class="glass-btn glass-btn-primary" :disabled="simulating" @click="runSimulation">
          {{ simulating ? '模拟中...' : '执行模拟' }}
        </button>
      </div>

      <div v-if="simError" class="sim-result sim-denied">
        <span class="pill pill-ruby mono">HTTP 403 · FAIL-CLOSED</span>
        <span class="sim-msg">{{ simError }}</span>
      </div>

      <div v-else-if="simResult" class="sim-result sim-allowed">
        <div class="sim-allowed-head">
          <span class="pill pill-mint mono">ALLOW · {{ simResult.decision.policyCode }}</span>
          <span class="mono sim-meta">
            {{ simResult.decision.providerType }} → {{ simResult.decision.namespace }}
            <template v-if="simResult.decision.crossZoneApproved"> · 已授权跨区</template>
          </span>
        </div>
        <div class="header-grid mono">
          <div v-for="(val, key) in simResult.injectedHeaders" :key="key" class="header-item">
            <span class="header-k">{{ key }}</span>
            <span class="header-v">{{ val }}</span>
          </div>
        </div>
      </div>
    </section>

    <a-modal
      v-model:open="createOpen"
      title="新建记忆路由策略"
      :confirmLoading="saving"
      @ok="onCreatePolicy"
    >
      <a-form layout="vertical" style="margin-top: 12px">
        <a-form-item label="策略编码" required>
          <a-input v-model:value="form.policyCode" placeholder="例如 legal-restricted-pg" />
        </a-form-item>
        <a-form-item label="部门 ID（填 * 表示租户默认）" required>
          <a-input v-model:value="form.deptId" placeholder="例如 finance 或 *" />
        </a-form-item>
        <a-form-item label="数据敏感等级" required>
          <a-select v-model:value="form.sensitivityLevel">
            <a-select-option v-for="lvl in sensitivityLevels" :key="lvl" :value="lvl">
              {{ lvl }}
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="记忆后端类型" required>
          <a-select v-model:value="form.providerType">
            <a-select-option v-for="pt in providerTypes" :key="pt" :value="pt">
              {{ pt }}
            </a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="隔离命名空间" required>
          <a-input v-model:value="form.namespace" placeholder="例如 acme/legal/restricted" />
        </a-form-item>
        <a-form-item label="后端地址（本地后端可留空）">
          <a-input v-model:value="form.endpointUrl" placeholder="http://qdrant.internal:6333" />
        </a-form-item>
        <a-form-item label="优先级（越小越优先）">
          <a-input-number v-model:value="form.priority" :min="1" :max="9999" style="width: 100%" />
        </a-form-item>
        <a-form-item label="说明">
          <a-input v-model:value="form.description" placeholder="一句话说明用途" />
        </a-form-item>
        <a-form-item>
          <a-checkbox v-model:checked="form.allowCrossZoneRead">允许受控跨区只读</a-checkbox>
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  apiRequest,
  HttpApiError,
  type MemoryProviderType,
  type MemoryRouteSimulationResponse,
  type MemoryRoutingPolicy,
  type ProfileView,
  type SensitivityLevel,
} from '../api/client'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const loading = ref(false)
const saving = ref(false)
const simulating = ref(false)
const createOpen = ref(false)
const policies = ref<MemoryRoutingPolicy[]>([])
const profiles = ref<ProfileView[]>([])
const simResult = ref<MemoryRouteSimulationResponse | null>(null)
const simError = ref('')

const sensitivityLevels: SensitivityLevel[] = ['PUBLIC', 'INTERNAL', 'CONFIDENTIAL', 'RESTRICTED']
const providerTypes: MemoryProviderType[] = ['HERMES_LOCAL', 'PGVECTOR', 'QDRANT', 'REDIS_VEC', 'MEM0', 'HONCHO']

const form = reactive({
  policyCode: '',
  deptId: 'finance',
  sensitivityLevel: 'INTERNAL' as SensitivityLevel,
  providerType: 'PGVECTOR' as MemoryProviderType,
  namespace: '',
  endpointUrl: '',
  priority: 50,
  allowCrossZoneRead: false,
  description: '',
})

const simForm = reactive<{
  profileId: number | undefined
  sensitivityLevel: SensitivityLevel
  targetZone: string
}>({
  profileId: undefined,
  sensitivityLevel: 'RESTRICTED',
  targetZone: '',
})

const columns = computed(() => {
  const base = [
    { title: '策略编码', key: 'policyCode', width: 220 },
    { title: '部门', key: 'deptId', width: 120 },
    { title: '敏感等级', key: 'sensitivityLevel', width: 130 },
    { title: '记忆后端', key: 'providerType', width: 130 },
    { title: '命名空间 / 地址', key: 'namespace' },
    { title: '跨区策略', key: 'crossZone', width: 100 },
    { title: '优先级', dataIndex: 'priority', key: 'priority', width: 76 },
    { title: '状态', key: 'enabled', width: 80 },
  ]
  if (auth.isOrgAdmin) {
    base.push({ title: '操作', key: 'actions', width: 210 })
  }
  return base
})

function sensitivityClass(level: SensitivityLevel) {
  if (level === 'RESTRICTED') return 'pill-ruby'
  if (level === 'CONFIDENTIAL') return 'pill-amber'
  if (level === 'INTERNAL') return 'pill-cobalt'
  return 'pill-mint'
}

async function loadAll() {
  loading.value = true
  try {
    const [p, profs] = await Promise.all([
      apiRequest<MemoryRoutingPolicy[]>('/api/memory-routes'),
      apiRequest<ProfileView[]>('/api/profiles'),
    ])
    policies.value = p
    profiles.value = profs
    if (!simForm.profileId && profs.length > 0) {
      simForm.profileId = profs[0].id
      simForm.sensitivityLevel = profs[0].sensitivityLevel || 'INTERNAL'
    }
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载记忆路由策略失败')
  } finally {
    loading.value = false
  }
}

async function onCreatePolicy() {
  saving.value = true
  try {
    await apiRequest('/api/memory-routes', {
      method: 'POST',
      body: JSON.stringify({ ...form, enabled: true }),
    })
    message.success('记忆路由策略已创建')
    createOpen.value = false
    form.policyCode = ''
    form.namespace = ''
    form.endpointUrl = ''
    form.description = ''
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '创建策略失败')
  } finally {
    saving.value = false
  }
}

async function toggleField(record: MemoryRoutingPolicy, field: 'enabled' | 'allowCrossZoneRead') {
  try {
    await apiRequest(`/api/memory-routes/${record.id}`, {
      method: 'PATCH',
      body: JSON.stringify({ [field]: !record[field] }),
    })
    message.success('策略已更新')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '更新策略失败')
  }
}

async function removePolicy(id: number) {
  try {
    await apiRequest(`/api/memory-routes/${id}`, { method: 'DELETE' })
    message.success('策略已删除')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '删除策略失败')
  }
}

async function runSimulation() {
  simulating.value = true
  simError.value = ''
  simResult.value = null
  try {
    simResult.value = await apiRequest<MemoryRouteSimulationResponse>('/api/memory-routes/simulate', {
      method: 'POST',
      body: JSON.stringify({
        profileId: simForm.profileId,
        sensitivityLevel: simForm.sensitivityLevel,
        targetZone: simForm.targetZone.trim() || undefined,
      }),
    })
  } catch (err) {
    if (err instanceof HttpApiError && err.status === 403) {
      simError.value = err.message
    } else {
      message.error(err instanceof Error ? err.message : '模拟失败')
    }
  } finally {
    simulating.value = false
  }
}

onMounted(loadAll)
</script>

<style scoped>
.memory-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.head-btns {
  display: flex;
  gap: 8px;
}

.table-card,
.sim-card {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.card-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-primary);
}

.sim-sub {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-top: 2px;
}

.policy-code-cell,
.ns-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.strong-text {
  font-weight: 600;
  color: var(--ink-primary);
}

.cell-desc {
  font-size: 11px;
  color: var(--ink-muted);
}

.row-actions {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}

.sim-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.sim-result {
  padding: 12px 16px;
  border-radius: 14px;
  border: 1px solid var(--hairline);
}

.sim-denied {
  background: var(--accent-ruby-soft);
  border-color: rgba(225, 29, 72, 0.2);
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.sim-msg {
  font-size: 13px;
  color: var(--accent-ruby-ink);
}

.sim-allowed {
  background: rgba(16, 185, 129, 0.06);
  border-color: rgba(16, 185, 129, 0.2);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sim-allowed-head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.sim-meta {
  font-size: 12px;
  color: var(--ink-primary);
}

.header-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 8px;
}

.header-item {
  padding: 8px 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.8);
  border: 1px solid rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.header-k {
  font-size: 10px;
  color: var(--ink-muted);
}

.header-v {
  font-size: 12px;
  color: var(--ink-primary);
  word-break: break-all;
}
</style>
