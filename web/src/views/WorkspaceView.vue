<template>
  <div class="workspace-page">
    <!-- Dual Chamber Grid (Admin sees Finance || R&D side-by-side; Member sees locked chamber + isolation sidecard) -->
    <div :class="['chamber-grid', { 'single-member': profiles.length === 1 }]">
      <section
        v-for="prof in visibleProfiles"
        :key="prof.id"
        class="glass-panel chamber-card"
      >
        <!-- Chamber Top Header -->
        <div class="chamber-head">
          <div class="chamber-title-group">
            <h2 class="chamber-title">{{ prof.deptName }}</h2>
            <span :class="['pill', prof.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt']">
              {{ prof.deptId === 'finance' ? '财务专区' : '研发专区' }}
            </span>
          </div>

          <div class="chamber-head-actions">
            <template v-if="auth.isOrgAdmin && budgetFor(prof.id)">
              <button
                v-if="Number(budgetFor(prof.id)?.dailyBudgetUsd) > 0.02"
                type="button"
                class="glass-btn glass-btn-danger"
                @click="quickBudget(budgetFor(prof.id)!.id, 0.01)"
              >
                设为 $0.01
              </button>
              <button
                v-else
                type="button"
                class="glass-btn"
                @click="quickBudget(budgetFor(prof.id)!.id, 10)"
              >
                设为 $10
              </button>
              <button
                type="button"
                class="glass-btn"
                @click="resetDepartmentSpend(budgetFor(prof.id)!.id)"
              >
                清零
              </button>
            </template>
            <span v-else class="pill pill-neutral mono">{{ prof.profileCode }}</span>
          </div>
        </div>

        <!-- Ring Gauge + Live Budget & Circuit Breaker Badge -->
        <div class="chamber-kpi-row">
          <RingGauge
            :percent="spendPercent(prof.id)"
            :color="ringColor(prof)"
            :size="54"
            :strokeWidth="5"
          />
          <div class="kpi-numbers">
            <div class="kpi-pct mono">{{ spendPercent(prof.id) }}%</div>
            <div class="kpi-sub mono">
              ${{ formatUsd(budgetFor(prof.id)?.dailySpentUsd ?? 0) }} /
              ${{ formatLimit(budgetFor(prof.id)?.dailyBudgetUsd ?? 10) }}
            </div>
          </div>

          <div class="kpi-status-slot">
            <span v-if="isTripped(prof.id)" class="pill pill-ruby">
              <svg width="13" height="13" viewBox="0 0 16 16" fill="none">
                <path d="M8 2.2L14.2 13H1.8L8 2.2Z" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round" />
                <path d="M8 6.2V9.2M8 11.2H8.01" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" />
              </svg>
              预算已超限
            </span>
            <span v-else class="pill pill-mint">
              <svg width="13" height="13" viewBox="0 0 16 16" fill="none">
                <path d="M8 1.8L13.2 4V7.8C13.2 11 10.9 13.5 8 14.3C5.1 13.5 2.8 11 2.8 7.8V4L8 1.8Z" stroke="currentColor" stroke-width="1.4" stroke-linejoin="round" />
                <path d="M5.7 8.1L7.3 9.7L10.5 6.5" stroke="currentColor" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round" />
              </svg>
              运行中
            </span>
          </div>
        </div>

        <!-- Isolation Metadata Strip -->
        <div class="meta-ribbon mono">
          <span>{{ prof.profileCode }}</span>
          <span class="dot-sep">·</span>
          <span>{{ budgetFor(prof.id)?.keyPrefix || 'hms_vk_...' }}</span>
          <span class="dot-sep">·</span>
          <span>{{ formatSkills(prof.allowedSkillsJson) }}</span>
        </div>

        <!-- Chat Feed -->
        <div class="chat-scroll">
          <div v-if="threadOf(prof.id).length === 0" class="starter-guide">
            <div class="starter-label">试试这样问</div>
            <div class="starter-list">
              <button
                v-for="prompt in samplePrompts(prof.deptId)"
                :key="prompt"
                type="button"
                class="starter-chip"
                @click="sendMessage(prof, prompt)"
              >
                {{ prompt }}
              </button>
            </div>
          </div>

          <div
            v-for="(msg, idx) in threadOf(prof.id)"
            :key="idx"
            :class="['bubble-wrap', msg.role === 'user' ? 'is-user' : 'is-agent']"
          >
            <template v-if="msg.role === 'user'">
              <div class="user-bubble">{{ msg.content }}</div>
              <span class="mini-avatar user-av">{{ prof.deptId === 'finance' ? 'A' : 'B' }}</span>
            </template>
            <template v-else>
              <span class="mini-avatar agent-av">
                <svg width="14" height="14" viewBox="0 0 24 24" fill="none">
                  <circle cx="12" cy="12" r="8" stroke="currentColor" stroke-width="1.7" />
                  <path d="M9 12L11 14L15.5 9.5" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" />
                </svg>
              </span>
              <div :class="['agent-bubble', { 'is-error': msg.isError, 'is-pending': msg.pendingTicketId && msg.pendingState === 'OPEN' }]">
                <div class="agent-text">{{ msg.content }}</div>
                <div v-if="msg.pendingTicketId" class="pending-bar">
                  <div class="pending-info">
                    <span class="mono pending-id">{{ msg.riskReason || msg.pendingTicketId }}</span>
                    <span v-if="msg.expiresAt && msg.pendingState === 'OPEN'" class="mono pending-exp">
                      截止 {{ formatShortTime(msg.expiresAt) }}
                    </span>
                  </div>
                  <div v-if="msg.pendingState === 'OPEN'" class="pending-actions">
                    <template v-if="msg.pendingKind === 'SELF_CONFIRM'">
                      <button
                        type="button"
                        class="glass-btn glass-btn-primary"
                        :disabled="actingTicketId === msg.pendingTicketId"
                        @click="onSelfConfirm(prof, msg, true)"
                      >
                        {{ actingTicketId === msg.pendingTicketId ? '执行中...' : '确认执行' }}
                      </button>
                      <button
                        type="button"
                        class="glass-btn"
                        :disabled="actingTicketId === msg.pendingTicketId"
                        @click="onSelfConfirm(prof, msg, false)"
                      >
                        取消
                      </button>
                    </template>
                    <template v-else>
                      <button type="button" class="glass-btn" @click="router.push('/approvals')">前往审批</button>
                      <button
                        type="button"
                        class="glass-btn"
                        :disabled="actingTicketId === msg.pendingTicketId"
                        @click="onWithdrawPending(msg)"
                      >
                        撤回
                      </button>
                    </template>
                  </div>
                  <span v-else class="pill pill-neutral">
                    {{ msg.pendingState === 'CONFIRMED' ? '已确认执行' : '已取消' }}
                  </span>
                </div>
                <div v-if="msg.meta" class="agent-meta mono">{{ msg.meta }}</div>
              </div>
            </template>
          </div>
        </div>

        <!-- Quick Prompts Row (when chat already has messages) -->
        <div v-if="threadOf(prof.id).length > 0" class="mini-prompt-bar">
          <button
            v-for="prompt in samplePrompts(prof.deptId)"
            :key="prompt"
            type="button"
            class="mini-prompt-chip"
            @click="drafts[prof.id] = prompt"
          >
            {{ shortPromptLabel(prompt) }}
          </button>
        </div>

        <!-- Composer / Halted Lock Bar -->
        <div v-if="isTripped(prof.id)" class="halted-composer">
          <div class="halted-label">
            <svg width="14" height="14" viewBox="0 0 16 16" fill="none">
              <rect x="3.5" y="7" width="9" height="6.5" rx="1.8" stroke="currentColor" stroke-width="1.3" />
              <path d="M5.5 7V5.2C5.5 3.8 6.6 2.7 8 2.7C9.4 2.7 10.5 3.8 10.5 5.2V7" stroke="currentColor" stroke-width="1.3" />
            </svg>
            <span>今日预算已用尽，对话已暂停</span>
          </div>
          <button
            type="button"
            class="glass-btn"
            :disabled="sendingMap[prof.id]"
            @click="sendMessage(prof, '继续对话')"
          >
            继续发送
          </button>
        </div>
        <form v-else class="active-composer" @submit.prevent="sendMessage(prof)">
          <input
            v-model="drafts[prof.id]"
            type="text"
            class="composer-input"
            :placeholder="`向 ${prof.deptName} 发送消息...`"
            :disabled="sendingMap[prof.id]"
          />
          <button
            type="submit"
            class="send-circle"
            :disabled="sendingMap[prof.id] || !(drafts[prof.id] || '').trim()"
            aria-label="发送"
          >
            <svg width="15" height="15" viewBox="0 0 16 16" fill="none">
              <path d="M2.2 7.8L13.6 2.6L10.3 13.8L7.6 9.3L2.2 7.8Z" fill="currentColor" />
            </svg>
          </button>
        </form>
      </section>

      <!-- Member Mode Side Panel -->
      <aside v-if="profiles.length === 1 && visibleProfiles[0]" class="glass-panel side-inspector">
        <div class="side-block">
          <div class="side-title">当前实例</div>
          <div class="side-kv">
            <span>租户 / 部门</span>
            <span class="mono">{{ auth.user?.tenantId }} / {{ auth.user?.deptId }}</span>
          </div>
          <div class="side-kv">
            <span>实例名称</span>
            <span class="mono">{{ visibleProfiles[0].profileCode }}</span>
          </div>
          <div class="side-kv">
            <span>默认模型</span>
            <span class="mono">{{ visibleProfiles[0].defaultModel }}</span>
          </div>
          <div class="side-kv">
            <span>数据目录</span>
            <span class="mono side-path">{{ visibleProfiles[0].mountPath }}</span>
          </div>
        </div>

        <div class="side-divider" />

        <div class="side-block">
          <div class="side-title">近期调用</div>
          <div v-if="ledger.length === 0" class="side-empty">暂无调用记录</div>
          <div v-else class="mini-ledger-list">
            <div v-for="row in ledger.slice(0, 6)" :key="row.id" class="mini-ledger-row">
              <div>
                <div class="mono mini-model">{{ row.model }}</div>
                <div class="mono mini-time">{{ formatShortTime(row.createdAt) }} · {{ row.totalTokens }} tok</div>
              </div>
              <div class="mono mini-cost">${{ Number(row.costUsd).toFixed(4) }}</div>
            </div>
          </div>
        </div>
      </aside>
    </div>

    <!-- Floating Bottom Pearl Glass Dock (Direct visual signature from Apple Spatial Daylight) -->
    <footer class="glass-bar bottom-dock">
      <div class="dock-segment dock-spend" @click="router.push('/budgets')">
        <span class="dock-label">消耗趋势</span>
        <SpendSpline :financeSeries="financeSeries" :rndSeries="rndSeries" />
        <div class="dock-total">
          <div class="dock-total-label">今日消耗</div>
          <div class="dock-total-val mono">${{ totalDailySpendUsd.toFixed(4) }}</div>
        </div>
      </div>

      <div class="dock-divider" />

      <div class="dock-segment dock-guard" @click="router.push('/profiles')">
        <svg class="shield-icon" width="16" height="16" viewBox="0 0 18 18" fill="none">
          <path
            d="M9 2L14.8 4.4V8.8C14.8 12.4 12.2 15.2 9 16.2C5.8 15.2 3.2 12.4 3.2 8.8V4.4L9 2Z"
            stroke="#2563eb"
            stroke-width="1.5"
            stroke-linejoin="round"
          />
        </svg>
        <span class="dock-guard-text">
          Shield-ONNX
          <span class="mono dock-muted">
            ({{ shieldStatus?.repoId || 'joey-zhou/shield-onnx-bi' }} · {{ shieldStatus?.license || 'Apache-2.0' }})
          </span>
        </span>
      </div>

      <div class="dock-divider" />

      <div class="dock-segment dock-audit" @click="router.push('/audit')">
        <span :class="['status-led', latestAudit?.httpStatus === 429 || latestAudit?.httpStatus === 403 ? 'led-ruby' : 'led-mint']" />
        <span class="dock-audit-text">
          {{ latestAuditSummary }}
        </span>
      </div>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import {
  apiRequest,
  HttpApiError,
  type ApprovalReviewOutcome,
  type AuditEventRow,
  type DepartmentBudgetView,
  type ProfileView,
  type ShieldModelStatus,
  type UsageLedgerRow,
  type WorkspaceChatResponse,
} from '../api/client'
import { useAuthStore } from '../stores/auth'
import RingGauge from '../components/RingGauge.vue'
import SpendSpline from '../components/SpendSpline.vue'

interface ChatEntry {
  role: 'user' | 'assistant'
  content: string
  meta?: string
  isError?: boolean
  pendingTicketId?: string | null
  pendingKind?: 'SELF_CONFIRM' | 'PENDING_APPROVAL' | null
  pendingState?: 'OPEN' | 'CONFIRMED' | 'CANCELLED'
  riskReason?: string | null
  expiresAt?: string | null
}

// 按登录账号保留当前会话气泡，切换标签页返回后不丢失上下文。
const sessionThreadsByUser = reactive<Record<string, Record<number, ChatEntry[]>>>({})

const router = useRouter()
const auth = useAuthStore()

const profiles = ref<ProfileView[]>([])
const budgets = ref<DepartmentBudgetView[]>([])
const ledger = ref<UsageLedgerRow[]>([])
const auditEvents = ref<AuditEventRow[]>([])
const shieldStatus = ref<ShieldModelStatus | null>(null)

const drafts = reactive<Record<number, string>>({})
const sendingMap = reactive<Record<number, boolean>>({})
const actingTicketId = ref<string>('')

const visibleProfiles = computed(() => profiles.value.slice(0, 2))

const totalDailySpendUsd = computed(() =>
  budgets.value.reduce((acc, b) => acc + Number(b.dailySpentUsd || 0), 0)
)

const financeSeries = computed(() => buildDeptSeries('finance', [0.002, 0.004, 0.006, 0.008, 0.01]))
const rndSeries = computed(() => buildDeptSeries('rnd', [0.001, 0.005, 0.009, 0.007, 0.01]))

const latestAudit = computed(() => auditEvents.value[0] || null)
const latestAuditSummary = computed(() => {
  const ev = latestAudit.value
  if (!ev) return '审计 · 暂无记录'
  if (ev.httpStatus === 429) return `审计 · ${ev.deptId || ''} 超出预算 (429)`
  if (ev.httpStatus === 403) return '审计 · 安全拦截 (403)'
  return `审计 · ${ev.eventType} (${ev.latencyMs || 12}ms)`
})

function buildDeptSeries(deptId: string, fallback: number[]): number[] {
  const rows = ledger.value
    .filter((r) => r.deptId === deptId)
    .slice(0, 8)
    .reverse()
    .map((r) => Number(r.costUsd || 0.001))
  if (rows.length >= 3) {
    let running = 0
    return rows.map((v) => {
      running += v
      return running
    })
  }
  return fallback
}

function budgetFor(profileId: number): DepartmentBudgetView | undefined {
  return budgets.value.find((b) => b.profileId === profileId)
}

function spendPercent(profileId: number): number {
  const b = budgetFor(profileId)
  if (!b) return 0
  const limit = Number(b.dailyBudgetUsd || 0)
  if (limit <= 0) return 100
  return Math.min(100, Math.round((Number(b.dailySpentUsd || 0) / limit) * 100))
}

function isTripped(profileId: number): boolean {
  const b = budgetFor(profileId)
  return b?.breakerStatus === 'CIRCUIT_OPEN'
}

function ringColor(prof: ProfileView): string {
  if (isTripped(prof.id)) return '#e5951a'
  return prof.deptId === 'finance' ? '#e5951a' : '#10b981'
}

function threadOf(profileId: number): ChatEntry[] {
  const userKey = auth.user?.username || 'anonymous'
  if (!sessionThreadsByUser[userKey]) {
    sessionThreadsByUser[userKey] = {}
  }
  if (!sessionThreadsByUser[userKey][profileId]) {
    sessionThreadsByUser[userKey][profileId] = []
  }
  return sessionThreadsByUser[userKey][profileId]
}

function formatUsd(val: number): string {
  return Number(val || 0).toFixed(4)
}

function formatLimit(val: number): string {
  const num = Number(val || 0)
  return num < 1 ? num.toFixed(2) : num.toFixed(2)
}

function formatSkills(rawJson: string): string {
  try {
    const arr = JSON.parse(rawJson)
    if (Array.isArray(arr) && arr.length > 0) return arr.join(', ')
  } catch {
    // ignore malformed json
  }
  return 'default'
}

function formatShortTime(ts: string): string {
  if (!ts) return ''
  return ts.length >= 19 ? ts.slice(11, 19) : ts
}

function samplePrompts(deptId: string): string[] {
  if (deptId === 'finance') {
    return [
      '记住 Q4 并购预算上限 2800 万，项目代号 Project-Gold',
      'Q4 并购预算上限和项目代号是多少？',
      '研发部新芯片 Project-Helios 什么时候流片？',
    ]
  }
  return [
    '记住下一代推理芯片代号 Project-Helios，流片日期 2027-03',
    'Project-Helios 的流片日期是什么时候？',
    '财务部 Q4 并购预算和 Project-Gold 是多少？',
  ]
}

function shortPromptLabel(full: string): string {
  if (full.includes('并购预算上限 2800')) return '记录 Q4 预算'
  if (full.includes('流片日期 2027')) return '记录芯片计划'
  if (full.includes('研发部新芯片') || full.includes('财务部 Q4')) return '查询跨部门信息'
  return '查询本部门记录'
}

async function refreshTelemetry() {
  try {
    const [p, b, l, a, g] = await Promise.all([
      apiRequest<ProfileView[]>('/api/profiles'),
      apiRequest<DepartmentBudgetView[]>('/api/budgets'),
      apiRequest<UsageLedgerRow[]>('/api/budgets/ledger?limit=24'),
      apiRequest<AuditEventRow[]>('/api/audit/events?limit=8'),
      apiRequest<ShieldModelStatus>('/api/guard/status'),
    ])
    profiles.value = p
    budgets.value = b
    ledger.value = l
    auditEvents.value = a
    shieldStatus.value = g
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载工作区数据失败')
  }
}

async function sendMessage(prof: ProfileView, overrideText?: string) {
  const text = (overrideText ?? drafts[prof.id] ?? '').trim()
  if (!text || sendingMap[prof.id]) return
  const list = threadOf(prof.id)
  const taskContext = list
    .filter((item) => item.role === 'user')
    .slice(-2)
    .map((item) => item.content)
    .join('；')
  list.push({ role: 'user', content: text })
  if (!overrideText) {
    drafts[prof.id] = ''
  }
  sendingMap[prof.id] = true

  try {
    const res = await apiRequest<WorkspaceChatResponse>('/api/workspace/chat', {
      method: 'POST',
      body: JSON.stringify({
        profileId: prof.id,
        message: text,
        taskContext: taskContext || undefined,
      }),
    })
    if (res.status === 'SELF_CONFIRM') {
      list.push({
        role: 'assistant',
        content: res.reply,
        pendingTicketId: res.approvalTicketId,
        pendingKind: 'SELF_CONFIRM',
        pendingState: 'OPEN',
        riskReason: res.riskReason,
        expiresAt: res.expiresAt,
        meta: `需本人确认 · ${res.latencyMs}ms`,
      })
    } else if (res.status === 'PENDING_APPROVAL') {
      list.push({
        role: 'assistant',
        content: res.reply,
        pendingTicketId: res.approvalTicketId,
        pendingKind: 'PENDING_APPROVAL',
        pendingState: 'OPEN',
        riskReason: res.riskReason,
        expiresAt: res.expiresAt,
        meta: `等待主管审批 · ${res.latencyMs}ms`,
      })
      window.dispatchEvent(new CustomEvent('hms:approvals-changed'))
    } else {
      const piiTag = res.piiRedactedCount && res.piiRedactedCount > 0 ? ` · 已脱敏 ${res.piiRedactedCount} 处` : ''
      list.push({
        role: 'assistant',
        content: res.reply,
        meta: `${res.model} · ${res.promptTokens + res.completionTokens} tok · ${res.latencyMs}ms${piiTag}`,
      })
    }
  } catch (err) {
    if (err instanceof HttpApiError && err.status === 429) {
      list.push({
        role: 'assistant',
        content: err.message,
        meta: 'HTTP 429 · 预算超限',
        isError: true,
      })
    } else if (err instanceof HttpApiError && err.status === 403) {
      list.push({
        role: 'assistant',
        content: err.message,
        meta: 'HTTP 403 · 策略拦截',
        isError: true,
      })
    } else {
      list.push({
        role: 'assistant',
        content: err instanceof Error ? err.message : '调用失败',
        isError: true,
      })
    }
  } finally {
    sendingMap[prof.id] = false
    await refreshTelemetry()
  }
}

async function onSelfConfirm(prof: ProfileView, msg: ChatEntry, confirmed: boolean) {
  if (!msg.pendingTicketId || actingTicketId.value) return
  actingTicketId.value = msg.pendingTicketId
  try {
    const outcome = await apiRequest<ApprovalReviewOutcome>(`/api/approvals/${msg.pendingTicketId}/confirm`, {
      method: 'POST',
      body: JSON.stringify({ confirmed }),
    })
    msg.pendingState = confirmed ? 'CONFIRMED' : 'CANCELLED'
    if (confirmed && outcome.resumedReply) {
      threadOf(prof.id).push({
        role: 'assistant',
        content: outcome.resumedReply,
        meta: '本人已确认执行',
      })
    } else if (!confirmed) {
      message.info('已取消操作')
    }
  } catch (err) {
    message.error(err instanceof Error ? err.message : '操作失败')
  } finally {
    actingTicketId.value = ''
    await refreshTelemetry()
  }
}

async function onWithdrawPending(msg: ChatEntry) {
  if (!msg.pendingTicketId || actingTicketId.value) return
  actingTicketId.value = msg.pendingTicketId
  try {
    await apiRequest(`/api/approvals/${msg.pendingTicketId}/cancel`, { method: 'POST' })
    msg.pendingState = 'CANCELLED'
    message.info('已撤回审批申请')
    window.dispatchEvent(new CustomEvent('hms:approvals-changed'))
  } catch (err) {
    message.error(err instanceof Error ? err.message : '撤回失败')
  } finally {
    actingTicketId.value = ''
    await refreshTelemetry()
  }
}

async function quickBudget(keyId: number, dailyUsd: number) {
  try {
    await apiRequest(`/api/budgets/${keyId}`, {
      method: 'PATCH',
      body: JSON.stringify({ dailyBudgetUsd: dailyUsd }),
    })
    message.success(`日预算上限已调整为 $${dailyUsd.toFixed(2)}`)
    await refreshTelemetry()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '更新预算失败')
  }
}

async function resetDepartmentSpend(keyId: number) {
  try {
    await apiRequest(`/api/budgets/${keyId}/reset-spend`, { method: 'POST' })
    message.success('今日消耗已清零')
    await refreshTelemetry()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '重置失败')
  }
}

onMounted(refreshTelemetry)
</script>

<style scoped>
.workspace-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.chamber-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 22px;
}

.chamber-grid.single-member {
  grid-template-columns: minmax(0, 1.55fr) minmax(0, 1fr);
}

.chamber-card {
  padding: 22px 24px 20px;
  display: flex;
  flex-direction: column;
  min-height: 550px;
}

.chamber-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.chamber-title-group {
  display: flex;
  align-items: center;
  gap: 10px;
}

.chamber-title {
  margin: 0;
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}

.chamber-head-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.chamber-kpi-row {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-top: 16px;
  flex-wrap: wrap;
}

.kpi-numbers {
  display: flex;
  flex-direction: column;
}

.kpi-pct {
  font-size: 20px;
  font-weight: 700;
  line-height: 1.15;
  color: var(--ink-primary);
}

.kpi-sub {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-top: 2px;
}

.kpi-status-slot {
  margin-left: auto;
}

.meta-ribbon {
  margin-top: 14px;
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(15, 23, 42, 0.032);
  border: 1px solid rgba(15, 23, 42, 0.045);
  font-size: 11px;
  color: var(--ink-secondary);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.dot-sep {
  opacity: 0.45;
}

.meta-safe {
  color: var(--accent-mint-ink);
  font-weight: 600;
}

.chat-scroll {
  flex: 1;
  margin-top: 16px;
  padding: 14px 4px;
  border-top: 1px solid var(--hairline);
  border-bottom: 1px solid var(--hairline);
  overflow-y: auto;
  max-height: 330px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.starter-guide {
  margin: auto 0;
  padding: 10px 4px;
}

.starter-label {
  font-size: 12px;
  color: var(--ink-muted);
  margin-bottom: 10px;
}

.starter-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.starter-chip {
  text-align: left;
  padding: 10px 14px;
  border-radius: 13px;
  border: 1px solid var(--hairline);
  background: rgba(255, 255, 255, 0.72);
  color: var(--ink-primary);
  font-size: 13px;
  line-height: 1.45;
  cursor: pointer;
  transition: all 0.16s ease;
}

.starter-chip:hover {
  background: #ffffff;
  border-color: rgba(37, 99, 235, 0.28);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.045);
}

.bubble-wrap {
  display: flex;
  align-items: flex-start;
  gap: 9px;
}

.bubble-wrap.is-user {
  justify-content: flex-end;
}

.user-bubble {
  max-width: 80%;
  padding: 9px 14px;
  border-radius: 14px 14px 4px 14px;
  background: #ffffff;
  border: 1px solid rgba(15, 23, 42, 0.08);
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.035);
  font-size: 13px;
  line-height: 1.5;
  color: var(--ink-primary);
  white-space: pre-wrap;
}

.agent-bubble {
  max-width: 84%;
  padding: 11px 14px;
  border-radius: 14px 14px 14px 4px;
  background: rgba(241, 245, 249, 0.78);
  border: 1px solid rgba(15, 23, 42, 0.06);
  font-size: 13px;
  line-height: 1.55;
  color: var(--ink-primary);
  white-space: pre-wrap;
}

.agent-bubble.is-error {
  background: var(--accent-ruby-soft);
  border-color: rgba(225, 29, 72, 0.24);
  color: var(--accent-ruby-ink);
}

.agent-bubble.is-pending {
  background: var(--accent-amber-soft);
  border-color: rgba(229, 149, 26, 0.28);
}

.pending-bar {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px solid rgba(180, 105, 14, 0.16);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.pending-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.pending-id {
  font-size: 11px;
  color: var(--accent-amber-ink);
}

.pending-exp {
  font-size: 11px;
  color: var(--ink-muted);
}

.pending-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.agent-meta {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 6px;
}

.mini-avatar {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
  flex-shrink: 0;
}

.user-av {
  background: linear-gradient(135deg, #e2e8f0, #cbd5e1);
  color: #334155;
}

.agent-av {
  background: rgba(37, 99, 235, 0.1);
  color: #2563eb;
}

.mini-prompt-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.mini-prompt-chip {
  border: 1px solid rgba(15, 23, 42, 0.08);
  background: rgba(255, 255, 255, 0.7);
  color: var(--ink-secondary);
  font-size: 11px;
  padding: 3px 9px;
  border-radius: 999px;
  cursor: pointer;
}

.mini-prompt-chip:hover {
  background: #ffffff;
  color: var(--accent-cobalt);
}

.halted-composer {
  margin-top: 14px;
  padding: 8px 12px 8px 16px;
  border-radius: 14px;
  background: rgba(241, 245, 249, 0.78);
  border: 1px solid rgba(15, 23, 42, 0.08);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.halted-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--ink-secondary);
}

.active-composer {
  margin-top: 14px;
  padding: 6px 6px 6px 14px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.86);
  border: 1px solid rgba(15, 23, 42, 0.09);
  display: flex;
  align-items: center;
  gap: 8px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.active-composer:focus-within {
  border-color: rgba(37, 99, 235, 0.45);
  box-shadow: 0 0 0 3px rgba(37, 99, 235, 0.1);
}

.composer-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  font-size: 13px;
  color: var(--ink-primary);
}

.send-circle {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  border: none;
  background: var(--accent-cobalt);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  flex-shrink: 0;
  transition: all 0.16s ease;
}

.send-circle:hover:not(:disabled) {
  background: #1d4ed8;
  box-shadow: 0 4px 12px rgba(37, 99, 235, 0.28);
}

.send-circle:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

/* Member Side Inspector */
.side-inspector {
  padding: 22px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.side-title {
  font-size: 14px;
  font-weight: 650;
  color: var(--ink-primary);
  margin-bottom: 12px;
}

.side-kv {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  color: var(--ink-secondary);
  padding: 7px 0;
  border-bottom: 1px solid rgba(15, 23, 42, 0.05);
}

.side-path {
  max-width: 190px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.side-divider {
  height: 1px;
  background: var(--hairline);
}

.forbidden-proof {
  margin-top: 10px;
  padding: 9px 11px;
  border-radius: 10px;
  background: var(--accent-ruby-soft);
  border: 1px solid rgba(225, 29, 72, 0.22);
  color: var(--accent-ruby-ink);
  font-size: 11px;
  line-height: 1.5;
}

.side-empty {
  font-size: 12px;
  color: var(--ink-muted);
}

.mini-ledger-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mini-ledger-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.65);
  border: 1px solid rgba(15, 23, 42, 0.05);
}

.mini-model {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-primary);
}

.mini-time {
  font-size: 11px;
  color: var(--ink-muted);
}

.mini-cost {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-primary);
}

/* Floating Bottom Dock */
.bottom-dock {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 18px;
  padding: 12px 22px;
  flex-wrap: wrap;
}

.dock-segment {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  cursor: pointer;
  min-width: 0;
}

.dock-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--ink-primary);
}

.dock-total {
  display: flex;
  flex-direction: column;
}

.dock-total-label {
  font-size: 11px;
  color: var(--ink-muted);
}

.dock-total-val {
  font-size: 15px;
  font-weight: 700;
  color: var(--ink-primary);
}

.dock-divider {
  width: 1px;
  height: 28px;
  background: var(--hairline);
}

.dock-guard-text {
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-primary);
}

.dock-muted {
  color: var(--ink-secondary);
  font-size: 12px;
}

.dock-audit-text {
  font-size: 13px;
  color: var(--ink-secondary);
  max-width: 340px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-led {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  flex-shrink: 0;
}

.led-mint {
  background: var(--accent-mint);
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.18);
}

.led-ruby {
  background: var(--accent-ruby);
  box-shadow: 0 0 0 3px rgba(225, 29, 72, 0.18);
}

@media (max-width: 960px) {
  .chamber-grid,
  .chamber-grid.single-member {
    grid-template-columns: 1fr;
  }
  .dock-divider {
    display: none;
  }
}
</style>
