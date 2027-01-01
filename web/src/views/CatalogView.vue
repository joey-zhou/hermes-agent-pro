<template>
  <div class="catalog-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">Profile 目录</h1>
        <div class="page-sub">经审批发布的企业标准模板库，成员仅可克隆已发布模板且不可私自提权</div>
      </div>

      <div class="catalog-controls">
        <div v-if="auth.user?.role !== 'MEMBER'" class="filter-pills">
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
        <button type="button" class="glass-btn" :disabled="loading" @click="loadTemplates">刷新</button>
        <button
          v-if="auth.user?.role !== 'MEMBER'"
          type="button"
          class="glass-btn glass-btn-primary"
          @click="draftOpen = true"
        >
          新建草稿
        </button>
      </div>
    </div>

    <div v-if="templates.length === 0 && !loading" class="glass-panel empty-card">
      <div class="empty-title">暂无符合条件的 Profile 模板</div>
      <div class="empty-sub">管理员审批上架后的标准模板会展示在此处。</div>
    </div>

    <div v-else class="catalog-grid">
      <section v-for="t in templates" :key="t.id" class="glass-panel tpl-card">
        <div class="tpl-head">
          <div>
            <div class="tpl-title-row">
              <h3 class="tpl-title">{{ t.displayName }}</h3>
              <span class="pill pill-neutral mono">v{{ t.version }}</span>
            </div>
            <div class="mono tpl-code">{{ t.templateCode }} · {{ t.category }}</div>
          </div>
          <span :class="['pill', statusClass(t.status)]">{{ statusLabel(t.status) }}</span>
        </div>

        <div v-if="t.description" class="tpl-desc">{{ t.description }}</div>

        <div class="tpl-specs">
          <div class="spec-row">
            <span class="spec-k">权限档位 / 护栏</span>
            <span class="tag-wrap">
              <span :class="['pill mono', t.toolTier === 'ELEVATED' ? 'pill-ruby' : (t.toolTier === 'RESTRICTED' ? 'pill-mint' : 'pill-cobalt')]">
                {{ t.toolTier }}
              </span>
              <span class="pill pill-neutral mono">{{ t.guardMode }}</span>
            </span>
          </div>
          <div class="spec-row">
            <span class="spec-k">数据敏感 / 预算上限</span>
            <span class="mono spec-v">{{ t.sensitivityLevel }} · ${{ Number(t.dailyBudgetUsd).toFixed(2) }}/日</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">默认模型 / 记忆策略</span>
            <span class="mono spec-v">{{ t.defaultModel }} · {{ t.memoryPolicyCode || '按部门默认' }}</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">授权 Skills</span>
            <div class="tag-wrap">
              <span v-for="sk in parseList(t.allowedSkillsJson)" :key="sk" class="pill pill-neutral mono">{{ sk }}</span>
            </div>
          </div>
          <div class="spec-row">
            <span class="spec-k">授权 MCP</span>
            <div class="tag-wrap">
              <span v-for="mcp in parseList(t.allowedMcpsJson)" :key="mcp" class="pill pill-neutral mono">{{ mcp }}</span>
            </div>
          </div>
        </div>

        <div v-if="t.reviewComment" class="review-note">
          审核备注：{{ t.reviewComment }}
        </div>

        <div class="tpl-actions">
          <button
            v-if="t.status === 'PUBLISHED'"
            type="button"
            class="glass-btn glass-btn-primary"
            @click="openCloneModal(t)"
          >
            克隆为实例
          </button>
          <button
            v-if="t.status === 'DRAFT' && auth.user?.role !== 'MEMBER'"
            type="button"
            class="glass-btn glass-btn-primary"
            @click="submitTemplate(t.id)"
          >
            提交审批
          </button>
          <template v-if="t.status === 'PENDING_REVIEW' && auth.isOrgAdmin">
            <button type="button" class="glass-btn glass-btn-primary" @click="reviewTemplate(t.id, true)">
              批准上架
            </button>
            <button type="button" class="glass-btn glass-btn-danger" @click="reviewTemplate(t.id, false)">
              退回草稿
            </button>
          </template>
          <button
            v-if="t.status === 'PUBLISHED' && auth.isOrgAdmin"
            type="button"
            class="glass-btn glass-btn-danger"
            @click="deprecateTemplate(t.id)"
          >
            下架
          </button>
        </div>
      </section>
    </div>

    <a-modal
      v-model:open="draftOpen"
      title="新建 Profile 模板草稿"
      :confirmLoading="savingDraft"
      @ok="onCreateDraft"
    >
      <a-form layout="vertical" style="margin-top: 12px">
        <a-form-item label="模板编码" required>
          <a-input v-model:value="draftForm.templateCode" placeholder="例如 support-agent-std" />
        </a-form-item>
        <a-form-item label="显示名称" required>
          <a-input v-model:value="draftForm.displayName" placeholder="例如 客服工单标准模板" />
        </a-form-item>
        <a-form-item label="说明">
          <a-input v-model:value="draftForm.description" placeholder="一句话说明适用场景" />
        </a-form-item>
        <a-form-item label="工具权限档位">
          <a-select v-model:value="draftForm.toolTier">
            <a-select-option value="RESTRICTED">RESTRICTED（只读受限）</a-select-option>
            <a-select-option value="STANDARD">STANDARD（常规业务）</a-select-option>
            <a-select-option value="ELEVATED">ELEVATED（高权限运维）</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="安全护栏模式">
          <a-select v-model:value="draftForm.guardMode">
            <a-select-option value="BLOCK">BLOCK（严格阻断）</a-select-option>
            <a-select-option value="REQUIRE_APPROVAL">REQUIRE_APPROVAL（审批拦截）</a-select-option>
            <a-select-option value="AUDIT_ONLY">AUDIT_ONLY（仅审计）</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="数据敏感等级">
          <a-select v-model:value="draftForm.sensitivityLevel">
            <a-select-option value="PUBLIC">PUBLIC</a-select-option>
            <a-select-option value="INTERNAL">INTERNAL</a-select-option>
            <a-select-option value="CONFIDENTIAL">CONFIDENTIAL</a-select-option>
            <a-select-option value="RESTRICTED">RESTRICTED</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="授权 Skills（逗号分隔）">
          <a-input v-model:value="draftForm.skillsInput" placeholder="code-review, ci-logs" />
        </a-form-item>
        <a-form-item label="授权 MCP（逗号分隔）">
          <a-input v-model:value="draftForm.mcpsInput" placeholder="git-readonly" />
        </a-form-item>
        <a-form-item label="日预算上限 (USD)">
          <a-input-number v-model:value="draftForm.dailyBudgetUsd" :min="0.1" :step="1" style="width: 100%" />
        </a-form-item>
        <a-form-item label="月预算上限 (USD)">
          <a-input-number v-model:value="draftForm.monthlyBudgetUsd" :min="1" :step="10" style="width: 100%" />
        </a-form-item>
      </a-form>
    </a-modal>

    <a-modal
      v-model:open="cloneOpen"
      :title="`从模板克隆实例 · ${cloneTarget?.displayName || ''}`"
      :confirmLoading="cloning"
      @ok="onConfirmClone"
    >
      <div v-if="cloneTarget" class="clone-lock-box mono">
        锁定上限：{{ cloneTarget.toolTier }} · {{ cloneTarget.guardMode }} · {{ cloneTarget.sensitivityLevel }}
        · 日预算 ≤ ${{ Number(cloneTarget.dailyBudgetUsd).toFixed(2) }}
      </div>
      <a-form layout="vertical" style="margin-top: 12px">
        <a-form-item label="新实例编码" required>
          <a-input v-model:value="cloneForm.profileCode" placeholder="例如 fin-assistant-01" />
        </a-form-item>
        <a-form-item label="实例显示名称">
          <a-input v-model:value="cloneForm.deptName" placeholder="留空默认继承模板名称" />
        </a-form-item>
        <a-form-item v-if="auth.isOrgAdmin" label="目标部门 ID">
          <a-input v-model:value="cloneForm.deptId" placeholder="例如 finance 或 rnd" />
        </a-form-item>
        <a-form-item label="日预算上限 (USD，不可超出模板)">
          <a-input-number v-model:value="cloneForm.requestedDailyBudgetUsd" :min="0.01" :step="1" style="width: 100%" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { message } from 'ant-design-vue'
import {
  apiRequest,
  type CatalogStatus,
  type CatalogTemplateItem,
  type ProfileView,
  type SensitivityLevel,
  type ToolTier,
} from '../api/client'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const loading = ref(false)
const savingDraft = ref(false)
const cloning = ref(false)
const statusFilter = ref<string>('ALL')
const templates = ref<CatalogTemplateItem[]>([])
const draftOpen = ref(false)
const cloneOpen = ref(false)
const cloneTarget = ref<CatalogTemplateItem | null>(null)

const statusOptions = [
  { value: 'ALL', label: '全部' },
  { value: 'PUBLISHED', label: '已发布' },
  { value: 'PENDING_REVIEW', label: '待审批' },
  { value: 'DRAFT', label: '草稿' },
  { value: 'DEPRECATED', label: '已下架' },
]

const draftForm = reactive({
  templateCode: '',
  displayName: '',
  description: '',
  toolTier: 'STANDARD' as ToolTier,
  guardMode: 'REQUIRE_APPROVAL' as 'AUDIT_ONLY' | 'REQUIRE_APPROVAL' | 'BLOCK',
  sensitivityLevel: 'INTERNAL' as SensitivityLevel,
  skillsInput: '',
  mcpsInput: '',
  dailyBudgetUsd: 5,
  monthlyBudgetUsd: 100,
})

const cloneForm = reactive({
  profileCode: '',
  deptId: '',
  deptName: '',
  requestedDailyBudgetUsd: 5,
})

function statusLabel(status: CatalogStatus) {
  switch (status) {
    case 'DRAFT': return '草稿'
    case 'PENDING_REVIEW': return '待审批'
    case 'PUBLISHED': return '已发布'
    case 'DEPRECATED': return '已下架'
  }
}

function statusClass(status: CatalogStatus) {
  if (status === 'PUBLISHED') return 'pill-mint'
  if (status === 'PENDING_REVIEW') return 'pill-amber'
  if (status === 'DEPRECATED') return 'pill-ruby'
  return 'pill-neutral'
}

function parseList(rawJson: string): string[] {
  try {
    const arr = JSON.parse(rawJson)
    if (Array.isArray(arr) && arr.length > 0) return arr.map(String)
  } catch {
    // ignore
  }
  return ['none']
}

function toJsonArray(csv: string): string {
  const arr = csv.split(',').map((s) => s.trim()).filter(Boolean)
  return JSON.stringify(arr)
}

function onSelectStatus(val: string) {
  statusFilter.value = val
  loadTemplates()
}

async function loadTemplates() {
  loading.value = true
  try {
    const query = statusFilter.value !== 'ALL' && auth.user?.role !== 'MEMBER'
      ? `?status=${statusFilter.value}`
      : ''
    templates.value = await apiRequest<CatalogTemplateItem[]>(`/api/catalog/profiles${query}`)
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载目录失败')
  } finally {
    loading.value = false
  }
}

async function onCreateDraft() {
  savingDraft.value = true
  try {
    await apiRequest('/api/catalog/profiles', {
      method: 'POST',
      body: JSON.stringify({
        templateCode: draftForm.templateCode,
        displayName: draftForm.displayName,
        description: draftForm.description,
        toolTier: draftForm.toolTier,
        guardMode: draftForm.guardMode,
        sensitivityLevel: draftForm.sensitivityLevel,
        allowedSkillsJson: toJsonArray(draftForm.skillsInput),
        allowedMcpsJson: toJsonArray(draftForm.mcpsInput),
        dailyBudgetUsd: draftForm.dailyBudgetUsd,
        monthlyBudgetUsd: draftForm.monthlyBudgetUsd,
      }),
    })
    message.success('草稿已创建，请提交管理员审批')
    draftOpen.value = false
    draftForm.templateCode = ''
    draftForm.displayName = ''
    draftForm.description = ''
    await loadTemplates()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '创建草稿失败')
  } finally {
    savingDraft.value = false
  }
}

async function submitTemplate(id: number) {
  try {
    await apiRequest(`/api/catalog/profiles/${id}/submit`, { method: 'POST' })
    message.success('已提交审批')
    await loadTemplates()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '提交审批失败')
  }
}

async function reviewTemplate(id: number, approve: boolean) {
  try {
    await apiRequest(`/api/catalog/profiles/${id}/review`, {
      method: 'POST',
      body: JSON.stringify({ approve, comment: approve ? '符合安全基线，批准上架' : '请补充最小权限说明后重提' }),
    })
    message.success(approve ? '模板已批准上架' : '模板已退回草稿')
    await loadTemplates()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '审核失败')
  }
}

async function deprecateTemplate(id: number) {
  try {
    await apiRequest(`/api/catalog/profiles/${id}/deprecate`, {
      method: 'POST',
      body: JSON.stringify({ reason: '管理员下架旧版模板' }),
    })
    message.success('模板已下架')
    await loadTemplates()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '下架失败')
  }
}

function openCloneModal(tpl: CatalogTemplateItem) {
  cloneTarget.value = tpl
  cloneForm.profileCode = `${tpl.templateCode.slice(0, 20)}-clone`
  cloneForm.deptId = auth.user?.deptId || 'finance'
  cloneForm.deptName = ''
  cloneForm.requestedDailyBudgetUsd = Number(tpl.dailyBudgetUsd)
  cloneOpen.value = true
}

async function onConfirmClone() {
  if (!cloneTarget.value) return
  cloning.value = true
  try {
    const created = await apiRequest<ProfileView>(`/api/catalog/profiles/${cloneTarget.value.id}/clone`, {
      method: 'POST',
      body: JSON.stringify({
        profileCode: cloneForm.profileCode,
        deptId: auth.isOrgAdmin ? cloneForm.deptId : undefined,
        deptName: cloneForm.deptName || undefined,
        requestedDailyBudgetUsd: cloneForm.requestedDailyBudgetUsd,
      }),
    })
    message.success(`已克隆隔离实例 ${created.profileCode}`)
    cloneOpen.value = false
  } catch (err) {
    message.error(err instanceof Error ? err.message : '克隆失败')
  } finally {
    cloning.value = false
  }
}

onMounted(loadTemplates)
</script>

<style scoped>
.catalog-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.catalog-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.filter-pills {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.045);
}

.filter-pill {
  border: none;
  background: transparent;
  padding: 5px 12px;
  border-radius: 999px;
  font-size: 12px;
  color: var(--ink-secondary);
  cursor: pointer;
}

.filter-pill.active {
  background: #ffffff;
  color: var(--ink-primary);
  font-weight: 600;
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.08);
}

.empty-card {
  padding: 40px 24px;
  text-align: center;
}

.empty-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-primary);
}

.empty-sub {
  font-size: 13px;
  color: var(--ink-secondary);
  margin-top: 6px;
}

.catalog-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
}

.tpl-card {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.tpl-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.tpl-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tpl-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--ink-primary);
}

.tpl-code {
  font-size: 11px;
  color: var(--ink-muted);
  margin-top: 3px;
}

.tpl-desc {
  font-size: 13px;
  color: var(--ink-secondary);
  line-height: 1.5;
}

.tpl-specs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.spec-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  padding-bottom: 8px;
  border-bottom: 1px solid rgba(15, 23, 42, 0.05);
}

.spec-k {
  color: var(--ink-secondary);
  flex-shrink: 0;
}

.spec-v {
  color: var(--ink-primary);
}

.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  justify-content: flex-end;
}

.review-note {
  font-size: 12px;
  color: var(--ink-secondary);
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(15, 23, 42, 0.035);
}

.tpl-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.clone-lock-box {
  font-size: 11px;
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(37, 99, 235, 0.08);
  color: #1d4ed8;
}

@media (max-width: 960px) {
  .catalog-grid {
    grid-template-columns: 1fr;
  }
}
</style>
