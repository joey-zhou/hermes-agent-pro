<template>
  <div class="budgets-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">部门预算与费用账本</h1>
        <div class="page-sub">管理各部门日/月预算上限与模型调用明细</div>
      </div>
      <button type="button" class="glass-btn" :disabled="loading" @click="loadAll">
        {{ loading ? '刷新中...' : '刷新' }}
      </button>
    </div>

    <!-- Top 4 Airy Glass Summary Metrics -->
    <div class="kpi-strip">
      <div class="glass-panel kpi-card">
        <div class="kpi-label">今日总消耗</div>
        <div class="kpi-value mono">${{ totalDailyUsd.toFixed(6) }}</div>
        <div class="kpi-foot mono">≈ ¥{{ totalDailyCny.toFixed(4) }}</div>
      </div>
      <div class="glass-panel kpi-card">
        <div class="kpi-label">本月累计</div>
        <div class="kpi-value mono">${{ totalMonthlyUsd.toFixed(6) }}</div>
        <div class="kpi-foot">全部部门汇总</div>
      </div>
      <div class="glass-panel kpi-card">
        <div class="kpi-label">超限部门</div>
        <div class="kpi-value mono" :style="{ color: openBreakerCount > 0 ? 'var(--accent-ruby-ink)' : 'var(--accent-mint-ink)' }">
          {{ openBreakerCount }} / {{ budgets.length }}
        </div>
        <div class="kpi-foot">触顶自动暂停</div>
      </div>
      <div class="glass-panel kpi-card">
        <div class="kpi-label">近期调用</div>
        <div class="kpi-value mono">{{ ledger.length }}</div>
        <div class="kpi-foot mono">{{ totalTokensCount.toLocaleString() }} tokens</div>
      </div>
    </div>

    <!-- Department Circuit-Breaker Glass Cards -->
    <div class="dept-grid">
      <section v-for="b in budgets" :key="b.id" class="glass-panel dept-card">
        <div class="dept-top">
          <div class="dept-title-row">
            <span class="dept-name">{{ b.deptId.toUpperCase() }}</span>
            <span class="mono dept-key">{{ b.keyPrefix }}</span>
          </div>
          <span :class="['pill', breakerPillClass(b.breakerStatus)]">
            {{ breakerLabel(b.breakerStatus) }}
          </span>
        </div>

        <div class="dept-body">
          <RingGauge
            :percent="calcPercent(b.dailySpentUsd, b.dailyBudgetUsd)"
            :color="b.breakerStatus === 'CIRCUIT_OPEN' ? '#e11d48' : (b.deptId === 'finance' ? '#e5951a' : '#10b981')"
            :size="64"
            :strokeWidth="6"
          />
          <div class="dept-metrics">
            <div class="metric-line">
              <span class="metric-k">今日消耗</span>
              <span class="metric-v mono">
                ${{ Number(b.dailySpentUsd).toFixed(6) }}
                <span class="metric-cap">/ ${{ Number(b.dailyBudgetUsd).toFixed(4) }}</span>
              </span>
            </div>
            <div class="metric-line">
              <span class="metric-k">本月消耗</span>
              <span class="metric-v mono">
                ${{ Number(b.monthlySpentUsd).toFixed(6) }}
                <span class="metric-cap">/ ${{ Number(b.monthlyBudgetUsd).toFixed(2) }}</span>
              </span>
            </div>
            <div class="metric-line">
              <span class="metric-k">人民币折算</span>
              <span class="metric-v mono">¥{{ Number(b.dailySpentCny).toFixed(4) }} / ¥{{ Number(b.dailyBudgetCny).toFixed(2) }}</span>
            </div>
          </div>
        </div>

        <div v-if="auth.isOrgAdmin" class="dept-actions">
          <button type="button" class="glass-btn glass-btn-danger" @click="quickSetBudget(b.id, 0.01)">
            设为 $0.01
          </button>
          <button type="button" class="glass-btn" @click="quickSetBudget(b.id, 10)">设为 $10</button>
          <button type="button" class="glass-btn" @click="openEdit(b)">修改上限</button>
          <button type="button" class="glass-btn" @click="resetSpend(b.id)">清零</button>
        </div>
      </section>
    </div>

    <!-- Real-time Usage Ledger Glass Table -->
    <section class="glass-panel ledger-card spatial-table">
      <div class="ledger-head">
        <span class="ledger-title">实时模型调用费用账本</span>
        <span class="mono ledger-count">共 {{ ledger.length }} 条</span>
      </div>
      <a-table
        :dataSource="ledger"
        :columns="ledgerColumns"
        rowKey="id"
        size="middle"
        :loading="loading"
        :pagination="{ pageSize: 12 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'createdAt'">
            <span class="mono" style="color: var(--ink-secondary)">{{ formatTime(record.createdAt) }}</span>
          </template>
          <template v-else-if="column.key === 'deptId'">
            <span :class="['pill', record.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt']">
              {{ record.deptId }}
            </span>
          </template>
          <template v-else-if="column.key === 'tokens'">
            <span class="mono">{{ record.promptTokens }} / {{ record.completionTokens }} ({{ record.totalTokens }})</span>
          </template>
          <template v-else-if="column.key === 'cost'">
            <span class="mono" style="font-weight: 600">${{ Number(record.costUsd).toFixed(6) }}</span>
            <span class="mono" style="color: var(--ink-muted); font-size: 12px"> · ¥{{ Number(record.costCny).toFixed(4) }}</span>
          </template>
          <template v-else-if="column.key === 'latencyMs'">
            <span class="mono">{{ record.latencyMs }}ms</span>
          </template>
        </template>
      </a-table>
    </section>

    <a-modal v-model:open="editOpen" title="调整部门预算上限" :confirmLoading="saving" @ok="onSaveEdit">
      <a-form layout="vertical" style="margin-top: 12px">
        <a-form-item label="日预算上限 (USD)">
          <a-input-number v-model:value="editForm.dailyBudgetUsd" :min="0" :step="0.01" style="width: 100%" />
        </a-form-item>
        <a-form-item label="月预算上限 (USD)">
          <a-input-number v-model:value="editForm.monthlyBudgetUsd" :min="0" :step="1" style="width: 100%" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { apiRequest, type DepartmentBudgetView, type UsageLedgerRow } from '../api/client'
import { useAuthStore } from '../stores/auth'
import RingGauge from '../components/RingGauge.vue'

const auth = useAuthStore()
const loading = ref(false)
const budgets = ref<DepartmentBudgetView[]>([])
const ledger = ref<UsageLedgerRow[]>([])
const editOpen = ref(false)
const saving = ref(false)
const editForm = reactive({
  id: 0,
  dailyBudgetUsd: 10,
  monthlyBudgetUsd: 200,
})

const totalDailyUsd = computed(() => budgets.value.reduce((s, b) => s + Number(b.dailySpentUsd || 0), 0))
const totalDailyCny = computed(() => budgets.value.reduce((s, b) => s + Number(b.dailySpentCny || 0), 0))
const totalMonthlyUsd = computed(() => budgets.value.reduce((s, b) => s + Number(b.monthlySpentUsd || 0), 0))
const openBreakerCount = computed(() => budgets.value.filter((b) => b.breakerStatus === 'CIRCUIT_OPEN').length)
const totalTokensCount = computed(() => ledger.value.reduce((s, r) => s + Number(r.totalTokens || 0), 0))

const ledgerColumns = [
  { title: '时间', dataIndex: 'createdAt', key: 'createdAt', width: 175 },
  { title: '部门', dataIndex: 'deptId', key: 'deptId', width: 110 },
  { title: '协议', dataIndex: 'provider', key: 'provider', width: 95 },
  { title: '模型', dataIndex: 'model', key: 'model' },
  { title: 'Tokens (入 / 出 / 总)', key: 'tokens' },
  { title: '费用 (USD · CNY)', key: 'cost' },
  { title: '耗时', dataIndex: 'latencyMs', key: 'latencyMs', width: 85 },
]

function calcPercent(spent: number, limit: number): number {
  if (!limit || limit <= 0) return 100
  return Math.min(100, Math.round((Number(spent) / Number(limit)) * 100))
}

function breakerPillClass(status: string): string {
  if (status === 'CIRCUIT_OPEN') return 'pill-ruby'
  if (status === 'SOFT_ALERT') return 'pill-amber'
  return 'pill-mint'
}

function breakerLabel(status: string): string {
  if (status === 'CIRCUIT_OPEN') return '已超限'
  if (status === 'SOFT_ALERT') return '接近上限'
  return '正常'
}

function formatTime(ts: string): string {
  return ts ? ts.replace('T', ' ').slice(0, 19) : ''
}

async function loadAll() {
  loading.value = true
  try {
    const [b, l] = await Promise.all([
      apiRequest<DepartmentBudgetView[]>('/api/budgets'),
      apiRequest<UsageLedgerRow[]>('/api/budgets/ledger?limit=60'),
    ])
    budgets.value = b
    ledger.value = l
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载预算账本失败')
  } finally {
    loading.value = false
  }
}

async function quickSetBudget(id: number, dailyUsd: number) {
  try {
    await apiRequest(`/api/budgets/${id}`, {
      method: 'PATCH',
      body: JSON.stringify({ dailyBudgetUsd: dailyUsd }),
    })
    message.success(`日预算上限已更新为 $${dailyUsd.toFixed(2)} USD`)
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '更新失败')
  }
}

async function resetSpend(id: number) {
  try {
    await apiRequest(`/api/budgets/${id}/reset-spend`, { method: 'POST' })
    message.success('实时预算计数已清零')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '重置失败')
  }
}

function openEdit(row: DepartmentBudgetView) {
  editForm.id = row.id
  editForm.dailyBudgetUsd = Number(row.dailyBudgetUsd)
  editForm.monthlyBudgetUsd = Number(row.monthlyBudgetUsd)
  editOpen.value = true
}

async function onSaveEdit() {
  saving.value = true
  try {
    await apiRequest(`/api/budgets/${editForm.id}`, {
      method: 'PATCH',
      body: JSON.stringify({
        dailyBudgetUsd: editForm.dailyBudgetUsd,
        monthlyBudgetUsd: editForm.monthlyBudgetUsd,
      }),
    })
    editOpen.value = false
    message.success('预算上限已保存')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '保存失败')
  } finally {
    saving.value = false
  }
}

onMounted(loadAll)
</script>

<style scoped>
.budgets-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.kpi-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.kpi-card {
  padding: 18px 20px;
}

.kpi-label {
  font-size: 12px;
  color: var(--ink-secondary);
}

.kpi-value {
  font-size: 24px;
  font-weight: 700;
  letter-spacing: -0.02em;
  margin-top: 6px;
  color: var(--ink-primary);
}

.kpi-foot {
  font-size: 12px;
  color: var(--ink-muted);
  margin-top: 4px;
}

.dept-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
}

.dept-card {
  padding: 22px 24px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.dept-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.dept-title-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.dept-name {
  font-size: 17px;
  font-weight: 700;
  color: var(--ink-primary);
}

.dept-key {
  font-size: 12px;
  color: var(--ink-muted);
}

.dept-body {
  display: flex;
  align-items: center;
  gap: 20px;
}

.dept-metrics {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.metric-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
}

.metric-k {
  color: var(--ink-secondary);
}

.metric-v {
  font-weight: 600;
  color: var(--ink-primary);
}

.metric-cap {
  color: var(--ink-muted);
  font-weight: 400;
}

.dept-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 14px;
  border-top: 1px solid var(--hairline);
}

.ledger-card {
  padding: 18px 22px;
}

.ledger-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.ledger-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-primary);
}

.ledger-count {
  font-size: 12px;
  color: var(--ink-muted);
}

@media (max-width: 960px) {
  .kpi-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .dept-grid {
    grid-template-columns: 1fr;
  }
}
</style>
