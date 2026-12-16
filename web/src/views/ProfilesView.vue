<template>
  <div class="profiles-page">
    <div class="section-bar">
      <div>
        <h1 class="page-heading">实例池与护栏</h1>
        <div class="page-sub">管理各部门独立运行实例与本地安全护栏</div>
      </div>
      <div class="head-btns">
        <button type="button" class="glass-btn" :disabled="loading" @click="loadAll">刷新</button>
        <button
          v-if="auth.user?.role !== 'MEMBER'"
          type="button"
          class="glass-btn glass-btn-primary"
          @click="createOpen = true"
        >
          新建实例
        </button>
      </div>
    </div>

    <!-- Shield-ONNX Mount Card -->
    <section v-if="shieldStatus" class="glass-panel shield-card">
      <div class="shield-head">
        <div class="shield-title-group">
          <svg width="22" height="22" viewBox="0 0 20 20" fill="none">
            <path
              d="M10 2L16.5 4.7V9.6C16.5 13.7 13.7 16.8 10 18C6.3 16.8 3.5 13.7 3.5 9.6V4.7L10 2Z"
              stroke="#2563eb"
              stroke-width="1.6"
              stroke-linejoin="round"
            />
            <path d="M7.2 10.2L9.2 12.1L13.1 8.1" stroke="#2563eb" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          <div>
            <div class="shield-title">Shield-ONNX 安全护栏</div>
            <div class="shield-sub">
              <a :href="shieldStatus.huggingfaceUrl" target="_blank" rel="noreferrer" class="mono repo-link">
                {{ shieldStatus.repoId }}
              </a>
            </div>
          </div>
        </div>
        <div class="shield-badges">
          <span :class="['pill', shieldStatus.readyForInference ? 'pill-mint' : 'pill-amber']">
            {{ shieldStatus.readyForInference ? '已就绪' : '待挂载权重' }}
          </span>
          <span class="pill pill-cobalt mono">{{ shieldStatus.mode }}</span>
          <span class="pill pill-neutral mono">{{ shieldStatus.license }}</span>
        </div>
      </div>

      <div class="shield-meta-grid mono">
        <div class="shield-meta-box">
          <div class="meta-k">挂载目录</div>
          <div class="meta-v">{{ shieldStatus.mountDir }}</div>
        </div>
        <div class="shield-meta-box">
          <div class="meta-k">权重与分词器</div>
          <div class="meta-v">{{ shieldStatus.modelFile }} / {{ shieldStatus.tokenizerFile }}</div>
        </div>
        <div class="shield-meta-box">
          <div class="meta-k">IM 审批渠道</div>
          <div class="meta-v">
            飞书 {{ imStatus.feishuEnabled ? '已配置' : '未配置' }} · 企微 {{ imStatus.wecomEnabled ? '已配置' : '未配置' }}
          </div>
        </div>
      </div>

      <div v-if="auth.isOrgAdmin" class="policy-bar">
        <div class="policy-group">
          <span class="policy-label">拦截策略</span>
          <button
            v-for="m in guardModes"
            :key="m"
            type="button"
            :class="['glass-btn mono', { 'glass-btn-primary': shieldStatus.mode === m }]"
            @click="updateGuardPolicy({ mode: m })"
          >
            {{ m }}
          </button>
        </div>
        <button
          type="button"
          :class="['glass-btn', { 'glass-btn-primary': shieldStatus.enabled }]"
          @click="updateGuardPolicy({ onnxEnabled: !shieldStatus.enabled })"
        >
          ONNX 推理：{{ shieldStatus.enabled ? '开启' : '关闭' }}
        </button>
        <button
          type="button"
          :class="['glass-btn', { 'glass-btn-primary': shieldStatus.piiRedactionEnabled }]"
          @click="updateGuardPolicy({ piiRedactionEnabled: !shieldStatus.piiRedactionEnabled })"
        >
          PII 自动脱敏：{{ shieldStatus.piiRedactionEnabled ? '开启' : '关闭' }}
        </button>
      </div>
    </section>

    <!-- Isolated Runtime Cards Grid -->
    <div class="profile-grid">
      <section v-for="p in profiles" :key="p.id" class="glass-panel profile-card">
        <div class="prof-head">
          <div class="prof-title-wrap">
            <h3 class="prof-name">{{ p.deptName }}</h3>
            <span :class="['pill', p.deptId === 'finance' ? 'pill-amber' : 'pill-cobalt']">
              {{ p.profileCode }}
            </span>
          </div>
          <span :class="['pill', p.status === 'RUNNING' ? 'pill-mint' : (p.status === 'ERROR' ? 'pill-ruby' : 'pill-neutral')]">
            {{ p.status }}
          </span>
        </div>

        <div class="prof-specs">
          <div class="spec-row">
            <span class="spec-k">运行模式</span>
            <span class="mono spec-v">{{ p.runtimeMode }}</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">通信端点</span>
            <span class="mono spec-v">{{ p.endpointUrl }}</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">隔离挂载目录</span>
            <span class="mono spec-v spec-ellipsis" :title="p.mountPath">{{ p.mountPath }}</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">默认模型</span>
            <span class="mono spec-v">{{ p.defaultModel }}</span>
          </div>
          <div class="spec-row">
            <span class="spec-k">允许 Skills</span>
            <div class="tag-wrap">
              <span v-for="sk in parseList(p.allowedSkillsJson)" :key="sk" class="pill pill-neutral mono">{{ sk }}</span>
            </div>
          </div>
          <div class="spec-row">
            <span class="spec-k">允许 MCP</span>
            <div class="tag-wrap">
              <span v-for="mcp in parseList(p.allowedMcpsJson)" :key="mcp" class="pill pill-neutral mono">{{ mcp }}</span>
            </div>
          </div>
        </div>

        <div class="prof-actions">
          <button type="button" class="glass-btn" @click="probeHealth(p.id)">检测</button>
          <button
            v-if="auth.user?.role !== 'MEMBER'"
            type="button"
            class="glass-btn glass-btn-primary"
            @click="startProfile(p.id)"
          >
            启动
          </button>
          <button
            v-if="auth.user?.role !== 'MEMBER'"
            type="button"
            class="glass-btn glass-btn-danger"
            @click="stopProfile(p.id)"
          >
            停止
          </button>
        </div>
      </section>
    </div>

    <a-modal
      v-model:open="createOpen"
      title="新建隔离 Hermes Profile"
      :confirmLoading="creating"
      @ok="onCreateProfile"
    >
      <a-form layout="vertical" style="margin-top: 12px">
        <a-form-item label="部门 ID（小写字母/数字）" required>
          <a-input v-model:value="form.deptId" placeholder="例如 legal" />
        </a-form-item>
        <a-form-item label="部门名称" required>
          <a-input v-model:value="form.deptName" placeholder="例如 法务部 Legal" />
        </a-form-item>
        <a-form-item label="Profile 编码" required>
          <a-input v-model:value="form.profileCode" placeholder="例如 legal-core" />
        </a-form-item>
        <a-form-item label="运行模式">
          <a-select v-model:value="form.runtimeMode">
            <a-select-option value="PROCESS_PROFILE">PROCESS_PROFILE（隔离目录进程）</a-select-option>
            <a-select-option value="DOCKER_CONTAINER">DOCKER_CONTAINER（独立容器）</a-select-option>
          </a-select>
        </a-form-item>
        <a-form-item label="默认模型">
          <a-input v-model:value="form.defaultModel" placeholder="gpt-4o" />
        </a-form-item>
        <a-form-item label="日预算上限 (USD)">
          <a-input-number v-model:value="form.dailyBudgetUsd" :min="0.01" :step="1" style="width: 100%" />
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
  type ImIntegrationStatus,
  type ProfileView,
  type ShieldModelStatus,
} from '../api/client'
import { useAuthStore } from '../stores/auth'

const auth = useAuthStore()
const loading = ref(false)
const profiles = ref<ProfileView[]>([])
const shieldStatus = ref<ShieldModelStatus | null>(null)
const imStatus = ref<ImIntegrationStatus>({ feishuEnabled: false, wecomEnabled: false })
const createOpen = ref(false)
const creating = ref(false)
const guardModes: Array<'AUDIT_ONLY' | 'REQUIRE_APPROVAL' | 'BLOCK'> = [
  'AUDIT_ONLY',
  'REQUIRE_APPROVAL',
  'BLOCK',
]

const form = reactive({
  deptId: '',
  deptName: '',
  profileCode: '',
  runtimeMode: 'DOCKER_CONTAINER',
  defaultModel: 'gpt-4o',
  dailyBudgetUsd: 10,
})

function parseList(rawJson: string): string[] {
  try {
    const arr = JSON.parse(rawJson)
    if (Array.isArray(arr) && arr.length > 0) return arr.map(String)
  } catch {
    // ignore
  }
  return ['none']
}

async function loadAll() {
  loading.value = true
  try {
    const [p, g, im] = await Promise.all([
      apiRequest<ProfileView[]>('/api/profiles'),
      apiRequest<ShieldModelStatus>('/api/guard/status'),
      apiRequest<ImIntegrationStatus>('/api/im/status'),
    ])
    profiles.value = p
    shieldStatus.value = g
    imStatus.value = im
  } catch (err) {
    message.error(err instanceof Error ? err.message : '加载实例池失败')
  } finally {
    loading.value = false
  }
}

async function updateGuardPolicy(patch: {
  mode?: 'AUDIT_ONLY' | 'REQUIRE_APPROVAL' | 'BLOCK'
  onnxEnabled?: boolean
  piiRedactionEnabled?: boolean
}) {
  try {
    shieldStatus.value = await apiRequest<ShieldModelStatus>('/api/guard/policy', {
      method: 'PATCH',
      body: JSON.stringify(patch),
    })
    message.success('护栏策略已更新')
  } catch (err) {
    message.error(err instanceof Error ? err.message : '更新策略失败')
  }
}

async function onCreateProfile() {
  creating.value = true
  try {
    await apiRequest('/api/profiles', {
      method: 'POST',
      body: JSON.stringify(form),
    })
    message.success('隔离 Profile 创建成功，已签发受限代理密钥')
    createOpen.value = false
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '创建失败')
  } finally {
    creating.value = false
  }
}

async function probeHealth(id: number) {
  try {
    const h = await apiRequest<{ healthy: boolean; detail: string }>(`/api/profiles/${id}/health`)
    if (h.healthy) {
      message.success(`实例健康 (${h.detail})`)
    } else {
      message.warning(`实例未就绪 (${h.detail})`)
    }
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '探活失败')
  }
}

async function startProfile(id: number) {
  try {
    await apiRequest(`/api/profiles/${id}/start`, { method: 'POST' })
    message.success('已下发启动与纳管指令')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '启动失败')
  }
}

async function stopProfile(id: number) {
  try {
    await apiRequest(`/api/profiles/${id}/stop`, { method: 'POST' })
    message.success('实例已停止')
    await loadAll()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '停止失败')
  }
}

onMounted(loadAll)
</script>

<style scoped>
.profiles-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.head-btns {
  display: flex;
  gap: 8px;
}

.pipeline-strip {
  padding: 12px 20px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.pipe-node {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 12px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.035);
  font-size: 13px;
  font-weight: 500;
  color: var(--ink-primary);
}

.pipe-highlight {
  background: rgba(37, 99, 235, 0.09);
  color: #1d4ed8;
}

.pipe-step {
  font-size: 11px;
  color: var(--ink-muted);
}

.pipe-arrow {
  color: var(--ink-muted);
  font-size: 13px;
}

.shield-card {
  padding: 20px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.shield-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.shield-title-group {
  display: flex;
  align-items: center;
  gap: 12px;
}

.shield-title {
  font-size: 15px;
  font-weight: 650;
  color: var(--ink-primary);
}

.shield-sub {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-top: 2px;
}

.repo-link {
  color: var(--accent-cobalt);
  text-decoration: none;
}

.repo-link:hover {
  text-decoration: underline;
}

.shield-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.shield-meta-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.shield-meta-box {
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(15, 23, 42, 0.032);
  border: 1px solid rgba(15, 23, 42, 0.045);
}

.meta-k {
  font-size: 11px;
  color: var(--ink-muted);
}

.meta-v {
  font-size: 12px;
  color: var(--ink-primary);
  margin-top: 4px;
  word-break: break-all;
}

.policy-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding-top: 12px;
  border-top: 1px solid var(--hairline);
}

.policy-group {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.policy-label {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-right: 4px;
}

.profile-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px;
}

.profile-card {
  padding: 22px 24px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.prof-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.prof-title-wrap {
  display: flex;
  align-items: center;
  gap: 10px;
}

.prof-name {
  margin: 0;
  font-size: 17px;
  font-weight: 700;
  color: var(--ink-primary);
}

.prof-specs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.spec-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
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

.spec-ellipsis {
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  justify-content: flex-end;
}

.prof-actions {
  display: flex;
  gap: 8px;
  padding-top: 4px;
}

@media (max-width: 960px) {
  .shield-meta-grid,
  .profile-grid {
    grid-template-columns: 1fr;
  }
}
</style>
