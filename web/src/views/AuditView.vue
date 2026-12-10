<template>
  <div class="audit-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">审计日志</h1>
        <div class="page-sub">操作与模型调用记录</div>
      </div>

      <div class="audit-controls">
        <a-select
          v-model:value="eventTypeFilter"
          allowClear
          placeholder="按事件类型筛选"
          style="width: 210px"
          @change="loadEvents"
        >
          <a-select-option value="LLM_PROXY_CALL">LLM_PROXY_CALL</a-select-option>
          <a-select-option value="BUDGET_EXCEEDED">BUDGET_EXCEEDED</a-select-option>
          <a-select-option value="BUDGET_POLICY_UPDATED">BUDGET_POLICY_UPDATED</a-select-option>
          <a-select-option value="WORKSPACE_CHAT">WORKSPACE_CHAT</a-select-option>
          <a-select-option value="WORKSPACE_BUDGET_BLOCKED">WORKSPACE_BUDGET_BLOCKED</a-select-option>
          <a-select-option value="GUARD_BLOCKED">GUARD_BLOCKED</a-select-option>
          <a-select-option value="AUTH_LOGIN">AUTH_LOGIN</a-select-option>
        </a-select>
        <button type="button" class="glass-btn" :disabled="loading" @click="loadEvents">
          {{ loading ? '加载中...' : '刷新' }}
        </button>
      </div>
    </div>

    <section class="glass-panel audit-card spatial-table">
      <a-table
        :dataSource="events"
        :columns="columns"
        rowKey="id"
        size="middle"
        :loading="loading"
        :pagination="{ pageSize: 16 }"
      >
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'createdAt'">
            <span class="mono" style="color: var(--ink-secondary)">{{ formatTime(record.createdAt) }}</span>
          </template>
          <template v-else-if="column.key === 'eventType'">
            <span :class="['pill mono', eventPillClass(record.eventType)]">{{ record.eventType }}</span>
          </template>
          <template v-else-if="column.key === 'deptId'">
            <span v-if="record.deptId" :class="['pill', record.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt']">
              {{ record.deptId }}
            </span>
            <span v-else class="mono" style="color: var(--ink-muted)">—</span>
          </template>
          <template v-else-if="column.key === 'httpStatus'">
            <span :class="['pill mono', statusPillClass(record.httpStatus)]">{{ record.httpStatus }}</span>
          </template>
          <template v-else-if="column.key === 'guardVerdict'">
            <span :class="['pill mono', verdictPillClass(record.guardVerdict)]">{{ record.guardVerdict }}</span>
          </template>
          <template v-else-if="column.key === 'costUsd'">
            <span class="mono">${{ Number(record.costUsd || 0).toFixed(6) }}</span>
          </template>
        </template>
      </a-table>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { message } from 'ant-design-vue'
import { apiRequest, type AuditEventRow } from '../api/client'

const loading = ref(false)
const events = ref<AuditEventRow[]>([])
const eventTypeFilter = ref<string | undefined>(undefined)

const columns = [
  { title: '时间', dataIndex: 'createdAt', key: 'createdAt', width: 170 },
  { title: '事件类型', dataIndex: 'eventType', key: 'eventType', width: 215 },
  { title: '部门', dataIndex: 'deptId', key: 'deptId', width: 100 },
  { title: '状态', dataIndex: 'httpStatus', key: 'httpStatus', width: 80 },
  { title: '护栏裁决', dataIndex: 'guardVerdict', key: 'guardVerdict', width: 115 },
  { title: '模型', dataIndex: 'model', key: 'model', width: 115 },
  { title: 'Tokens', dataIndex: 'totalTokens', key: 'totalTokens', width: 85 },
  { title: '费用 (USD)', dataIndex: 'costUsd', key: 'costUsd', width: 110 },
  { title: '摘要', dataIndex: 'summary', key: 'summary' },
]

function formatTime(ts: string): string {
  return ts ? ts.replace('T', ' ').slice(0, 19) : ''
}

function eventPillClass(type: string): string {
  if (type.includes('EXCEEDED') || type.includes('BLOCKED')) return 'pill-ruby'
  if (type.includes('UPDATED')) return 'pill-amber'
  if (type.includes('PROXY')) return 'pill-cobalt'
  return 'pill-neutral'
}

function statusPillClass(code: number): string {
  if (code === 429) return 'pill-ruby'
  if (code === 403 || code === 401) return 'pill-amber'
  return 'pill-mint'
}

function verdictPillClass(verdict: string): string {
  if (verdict === 'BLOCK') return 'pill-ruby'
  if (verdict === 'ALLOW') return 'pill-mint'
  return 'pill-amber'
}

async function loadEvents() {
  loading.value = true
  try {
    const query = eventTypeFilter.value
      ? `?eventType=${encodeURIComponent(eventTypeFilter.value)}&limit=100`
      : '?limit=100'
    events.value = await apiRequest<AuditEventRow[]>(`/api/audit/events${query}`)
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载审计日志失败')
  } finally {
    loading.value = false
  }
}

onMounted(loadEvents)
</script>

<style scoped>
.audit-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.audit-controls {
  display: flex;
  align-items: center;
  gap: 10px;
}

.audit-card {
  padding: 18px 22px;
}
</style>
