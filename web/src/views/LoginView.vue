<template>
  <div class="login-stage">
    <div class="glass-panel login-card">
      <div class="login-brand">
        <svg width="32" height="32" viewBox="0 0 28 28" fill="none">
          <path
            d="M4 7.5C9.8 7.5 14.5 9.8 23.5 14.2C18.2 14.2 14.1 13.4 9.5 11.4C12.8 14.2 16.2 15.8 21.8 17.4C16.8 17.8 12.6 17.1 8.4 15.2C11.2 17.9 14.2 19.6 18.5 20.6C12.6 21.2 7.5 19.2 4 14.5V7.5Z"
            fill="url(#loginWingGrad)"
          />
          <defs>
            <linearGradient id="loginWingGrad" x1="4" y1="7" x2="24" y2="21" gradientUnits="userSpaceOnUse">
              <stop stop-color="#3b82f6" />
              <stop offset="1" stop-color="#1d4ed8" />
            </linearGradient>
          </defs>
        </svg>
        <div>
          <div class="login-title">Hermes Agent Pro</div>
          <div class="login-sub">企业多租户控制面</div>
        </div>
      </div>

      <a-form layout="vertical" @submit.prevent="onSubmit" style="margin-top: 22px">
        <a-form-item label="企业账号">
          <a-input v-model:value="username" size="large" placeholder="admin / fin_alice / rnd_bob" />
        </a-form-item>
        <a-form-item label="登录密码">
          <a-input-password v-model:value="password" size="large" placeholder="输入密码" />
        </a-form-item>
        <button type="submit" class="glass-btn glass-btn-primary login-submit" :disabled="loading">
          {{ loading ? '正在进入工作区...' : '进入控制面' }}
        </button>
      </a-form>

      <div v-if="auth.demoAccounts.length > 0" class="demo-section">
        <div class="demo-caption">演示账号（密码 Demo@2026）</div>
        <div class="demo-cards">
          <button
            v-for="acc in auth.demoAccounts"
            :key="acc.username"
            type="button"
            class="demo-chip"
            @click="quickLogin(acc.username)"
          >
            <span class="demo-name">{{ acc.displayName }}</span>
            <span class="mono demo-role">{{ acc.deptId }} · {{ acc.role }}</span>
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { useAuthStore } from '../stores/auth'

const router = useRouter()
const auth = useAuthStore()

const username = ref('admin')
const password = ref('Demo@2026')
const loading = ref(false)

onMounted(() => {
  auth.loadDemoAccounts()
})

async function onSubmit() {
  loading.value = true
  try {
    await auth.login(username.value, password.value)
    router.push('/workspace')
  } catch (err) {
    message.error(err instanceof Error ? err.message : '登录失败')
  } finally {
    loading.value = false
  }
}

async function quickLogin(targetUser: string) {
  username.value = targetUser
  password.value = 'Demo@2026'
  await onSubmit()
}
</script>

<style scoped>
.login-stage {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
}

.login-card {
  width: 100%;
  max-width: 460px;
  padding: 32px;
}

.login-brand {
  display: flex;
  align-items: center;
  gap: 14px;
}

.login-title {
  font-size: 21px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}

.login-sub {
  font-size: 12px;
  color: var(--ink-secondary);
  margin-top: 2px;
}

.login-submit {
  width: 100%;
  height: 42px;
  font-size: 14px;
  border-radius: 12px;
}

.demo-section {
  margin-top: 24px;
  padding-top: 18px;
  border-top: 1px solid var(--hairline);
}

.demo-caption {
  font-size: 12px;
  color: var(--ink-muted);
  margin-bottom: 10px;
}

.demo-cards {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.demo-chip {
  text-align: left;
  padding: 9px 11px;
  border-radius: 12px;
  border: 1px solid var(--hairline);
  background: rgba(255, 255, 255, 0.72);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 2px;
  transition: all 0.15s ease;
}

.demo-chip:hover {
  background: #ffffff;
  border-color: rgba(37, 99, 235, 0.28);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.05);
}

.demo-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--ink-primary);
}

.demo-role {
  font-size: 11px;
  color: var(--ink-muted);
}
</style>
