<template>
  <div class="approvals-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">审批队列</h1>
        <div class="page-sub">不可逆高危操作审批，超时未处理自动取消</div>
      </div>

      <div class="approval-controls">
        <div class="filter-pills">
          <button
            v-for="opt in statusOptions"
            :key="opt.value"
            type="button"
            :class="['filter-pill', { active: statusFilter === opt.value }]"
            @click="onSelectStatus(opt.value)"
          >
            {{ opt.label }}
          </button>
        </div>
        <button type="button" class="glass-btn" :disabled="loading" @click="loadTickets">
          {{ loading ? '加载中...' : '刷新' }}
        </button>
      </div>
    </div>

    <div v-if="tickets.length === 0 && !loading" class="glass-panel empty-card">
      <div class="empty-title">暂无审批单</div>
      <div class="empty-sub">涉及删库或系统级变更等不可逆请求会进入此队列。</div>
    </div>

    <div v-else class="ticket-list">
      <section v-for="t in tickets" :key="t.ticketId" class="glass-panel ticket-card">
        <div class="ticket-head">
          <div class="ticket-head-left">
            <span class="mono ticket-id">{{ t.ticketId }}</span>
            <span :class="['pill', t.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt']">{{ t.deptId }}</span>
            <span :class="['pill mono', t.riskLevel === 'CRITICAL' ? 'pill-ruby' : 'pill-amber']">{{ t.riskLevel }}</span>
            <span class="pill pill-neutral mono">{{ t.toolName }}</span>
          </div>
          <span :class="['pill', statusPillClass(t.status)]">{{ statusLabel(t.status) }}</span>
        </div>

        <div class="ticket-reason">{{ t.riskReason }}</div>

        <div v-if="extractTaskContext(t.argsJson)" class="ticket-ctx">
          <span class="ctx-label">任务背景</span>
          <span class="ctx-val">{{ extractTaskContext(t.argsJson) }}</span>
        </div>

        <div class="ticket-cmd mono">{{ extractCommand(t.argsJson) }}</div>

        <div class="ticket-meta mono">
          <span>发起人 {{ t.requesterUserId }}</span>
          <span>·</span>
          <span>创建 {{ formatTime(t.createdAt) }}</span>
          <template v-if="t.status === 'PENDING' && t.expiresAt">
            <span>·</span>
            <span>截止 {{ formatShortTime(t.expiresAt) }}</span>
          </template>
          <template v-if="t.reviewerId">
            <span>·</span>
            <span>处理人 {{ t.reviewerId }}</span>
          </template>
          <template v-if="t.status !== 'PENDING' && t.reviewComment">
            <span>·</span>
            <span>{{ t.reviewComment }}</span>
          </template>
        </div>

        <div v-if="resumedReplies[t.ticketId]" class="resumed-box">
          <div class="resumed-label">恢复执行结果</div>
          <div class="resumed-text">{{ resumedReplies[t.ticketId] }}</div>
        </div>

        <div v-if="t.status === 'PENDING' && (auth.isOrgAdmin || canWithdraw(t))" class="ticket-actions">
          <template v-if="auth.isOrgAdmin">
            <button
              type="button"
              class="glass-btn glass-btn-primary"
              :disabled="reviewingId === t.ticketId"
              @click="onReview(t.ticketId, true, false)"
            >
              {{ reviewingId === t.ticketId ? '处理中...' : '批准并执行' }}
            </button>
            <button
              type="button"
              class="glass-btn"
              :disabled="reviewingId === t.ticketId"
              @click="onReview(t.ticketId, true, true)"
            >
              批准且 24h 免审
            </button>
            <button
              type="button"
              class="glass-btn glass-btn-danger"
              :disabled="reviewingId === t.ticketId"
              @click="onReview(t.ticketId, false, false)"
            >
              驳回
            </button>
          </template>
          <button
            v-if="canWithdraw(t)"
            type="button"
            class="glass-btn"
            :disabled="reviewingId === t.ticketId"
            @click="onCancel(t.ticketId)"
          >
            撤回
          </button>
        </div>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import { apiRequest, type ApprovalReviewOutcome, type ApprovalTicket } from '../api/client'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const loading = ref(false)
const statusFilter = ref<string>('')
const tickets = ref<ApprovalTicket[]>([])
const reviewingId = ref<string>('')
const resumedReplies = reactive<Record<string, string>>({})

const statusOptions = [
  { label: '全部', value: '' },
  { label: '待审批', value: 'PENDING' },
  { label: '已批准', value: 'APPROVED' },
  { label: '已驳回', value: 'REJECTED' },
  { label: '已过期', value: 'EXPIRED' },
  { label: '已撤回', value: 'CANCELLED' },
]

function extractTaskContext(rawJson: string): string {
  try {
    const parsed = JSON.parse(rawJson)
    if (parsed && typeof parsed.taskContext === 'string') {
      return parsed.taskContext
    }
  } catch {
    // ignore
  }
  return ''
}

function extractCommand(rawJson: string): string {
  try {
    const parsed = JSON.parse(rawJson)
    if (parsed && typeof parsed.message === 'string') {
      return parsed.message
    }
  } catch {
    // fallback raw
  }
  return rawJson
}

function formatTime(ts: string): string {
  return ts ? ts.replace('T', ' ').slice(0, 19) : ''
}

function formatShortTime(ts: string): string {
  return ts && ts.length >= 19 ? ts.slice(11, 19) : ts
}

function canWithdraw(ticket: ApprovalTicket): boolean {
  return auth.isOrgAdmin || auth.user?.userId === ticket.requesterUserId
}

function statusPillClass(status: string): string {
  if (status === 'APPROVED') return 'pill-mint'
  if (status === 'REJECTED') return 'pill-ruby'
  if (status === 'EXPIRED' || status === 'CANCELLED') return 'pill-neutral'
  return 'pill-amber'
}

function statusLabel(status: string): string {
  if (status === 'APPROVED') return '已批准'
  if (status === 'REJECTED') return '已驳回'
  if (status === 'EXPIRED') return '已过期'
  if (status === 'CANCELLED') return '已撤回'
  return '待审批'
}

async function onSelectStatus(val: string) {
  statusFilter.value = val
  await loadTickets()
}

async function loadTickets() {
  loading.value = true
  try {
    const q = statusFilter.value ? `?status=${encodeURIComponent(statusFilter.value)}` : ''
    tickets.value = await apiRequest<ApprovalTicket[]>(`/api/approvals${q}`)
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载审批队列失败')
  } finally {
    loading.value = false
  }
}

async function onReview(ticketId: string, approved: boolean, grantExemption24h: boolean) {
  reviewingId.value = ticketId
  try {
    const outcome = await apiRequest<ApprovalReviewOutcome>(`/api/approvals/${ticketId}/review`, {
      method: 'POST',
      body: JSON.stringify({
        approved,
        comment: approved ? (grantExemption24h ? '已批准（24h 同类免审）' : '管理员批准') : '管理员驳回',
        grantExemption24h,
      }),
    })
    if (outcome.resumedReply) {
      resumedReplies[ticketId] = outcome.resumedReply
    }
    if (approved && outcome.exemption24hGranted) {
      message.success('已批准，24 小时内本部门同类操作改为本人确认')
    } else {
      message.success(approved ? '已批准并恢复执行' : '已驳回')
    }
    window.dispatchEvent(new CustomEvent('hms:approvals-changed'))
    await loadTickets()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '审批操作失败')
  } finally {
    reviewingId.value = ''
  }
}

async function onCancel(ticketId: string) {
  reviewingId.value = ticketId
  try {
    await apiRequest(`/api/approvals/${ticketId}/cancel`, { method: 'POST' })
    message.info('已撤回审批申请')
    window.dispatchEvent(new CustomEvent('hms:approvals-changed'))
    await loadTickets()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '撤回失败')
  } finally {
    reviewingId.value = ''
  }
}

onMounted(loadTickets)
</script>

<style scoped>
.approvals-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.approval-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.filter-pills {
  display: inline-flex;
  padding: 3px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.045);
  gap: 3px;
  flex-wrap: wrap;
}

.filter-pill {
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 12px;
  font-weight: 500;
  padding: 5px 12px;
  border-radius: 999px;
  cursor: pointer;
}

.filter-pill.active {
  background: #ffffff;
  color: var(--ink-primary);
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.06);
}

.empty-card {
  padding: 44px 24px;
  text-align: center;
}

.empty-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--ink-primary);
}

.empty-sub {
  font-size: 13px;
  color: var(--ink-muted);
  margin-top: 6px;
}

.ticket-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.ticket-card {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.ticket-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.ticket-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ticket-id {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
}

.ticket-reason {
  font-size: 14px;
  font-weight: 500;
  color: var(--ink-primary);
}

.ticket-ctx {
  display: flex;
  align-items: baseline;
  gap: 10px;
  padding: 9px 14px;
  border-radius: 12px;
  background: rgba(37, 99, 235, 0.05);
  border: 1px solid rgba(37, 99, 235, 0.12);
  font-size: 13px;
}

.ctx-label {
  font-size: 11px;
  font-weight: 600;
  color: #1d4ed8;
  flex-shrink: 0;
}

.ctx-val {
  color: var(--ink-primary);
  line-height: 1.45;
}

.ticket-cmd {
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.038);
  border: 1px solid rgba(15, 23, 42, 0.06);
  font-size: 13px;
  color: var(--ink-primary);
  word-break: break-all;
}

.ticket-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  font-size: 12px;
  color: var(--ink-muted);
}

.resumed-box {
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--accent-mint-soft);
  border: 1px solid rgba(16, 185, 129, 0.24);
}

.resumed-label {
  font-size: 11px;
  font-weight: 600;
  color: var(--accent-mint-ink);
  margin-bottom: 4px;
}

.resumed-text {
  font-size: 13px;
  color: var(--ink-primary);
  white-space: pre-wrap;
}

.ticket-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 4px;
}
</style>
