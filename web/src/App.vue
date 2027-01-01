<template>
  <a-config-provider
    :theme="{
      token: {
        colorPrimary: '#2563eb',
        borderRadius: 12,
        fontFamily: `-apple-system, BlinkMacSystemFont, 'SF Pro Display', 'PingFang SC', 'Microsoft YaHei', sans-serif`,
      },
    }"
  >
    <router-view v-if="route.meta.public" />

    <div v-else class="spatial-shell">
      <div class="spatial-container">
        <!-- Floating Top Pearl Glass Navigation Bar -->
        <header class="glass-bar top-nav">
          <div class="brand-lockup" @click="router.push('/workspace')">
            <svg class="brand-wing" width="26" height="26" viewBox="0 0 28 28" fill="none">
              <path
                d="M4 7.5C9.8 7.5 14.5 9.8 23.5 14.2C18.2 14.2 14.1 13.4 9.5 11.4C12.8 14.2 16.2 15.8 21.8 17.4C16.8 17.8 12.6 17.1 8.4 15.2C11.2 17.9 14.2 19.6 18.5 20.6C12.6 21.2 7.5 19.2 4 14.5V7.5Z"
                fill="url(#hermesWingGrad)"
              />
              <defs>
                <linearGradient id="hermesWingGrad" x1="4" y1="7" x2="24" y2="21" gradientUnits="userSpaceOnUse">
                  <stop stop-color="#3b82f6" />
                  <stop offset="1" stop-color="#1d4ed8" />
                </linearGradient>
              </defs>
            </svg>
            <span class="brand-name">Hermes Pro</span>
          </div>

          <!-- Center Segmented Navigation Pill -->
          <nav class="nav-segments" aria-label="主导航">
            <button
              v-for="item in navItems"
              :key="item.path"
              type="button"
              :class="['seg-tab', { active: route.path === item.path }]"
              @click="router.push(item.path)"
            >
              <span>{{ item.label }}</span>
              <span v-if="item.path === '/approvals' && pendingApprovals > 0" class="pending-badge mono">
                {{ pendingApprovals }}
              </span>
            </button>
          </nav>

          <!-- Right Identity Switcher & Logout -->
          <div class="nav-right">
            <a-dropdown placement="bottomRight" :trigger="['click']">
              <button type="button" class="identity-pill">
                <span class="avatar-dot">{{ initials }}</span>
                <span class="identity-text">
                  {{ auth.user?.tenantId }} · {{ auth.user?.displayName }}
                </span>
                <svg width="13" height="13" viewBox="0 0 16 16" fill="none">
                  <path d="M4.5 6.5L8 10L11.5 6.5" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" />
                </svg>
              </button>
              <template #overlay>
                <a-menu style="min-width: 230px; border-radius: 14px; padding: 6px">
                  <a-menu-item-group title="切换账号" v-if="auth.demoAccounts.length > 0">
                    <a-menu-item
                      v-for="acc in auth.demoAccounts"
                      :key="acc.username"
                      @click="onQuickSwitch(acc.username)"
                    >
                      <div class="menu-acc-row">
                        <span>{{ acc.displayName }}</span>
                        <span class="mono menu-acc-meta">{{ acc.deptId }} · {{ acc.role }}</span>
                      </div>
                    </a-menu-item>
                  </a-menu-item-group>
                  <a-menu-divider />
                  <a-menu-item key="logout" danger @click="onLogout">退出登录</a-menu-item>
                </a-menu>
              </template>
            </a-dropdown>
          </div>
        </header>

        <main class="main-stage">
          <router-view :key="viewRefreshKey" />
        </main>
      </div>
    </div>
  </a-config-provider>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { apiRequest } from './api/client'
import { useAuthStore } from './stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const viewRefreshKey = ref(0)
const pendingApprovals = ref(0)

const navItems = [
  { path: '/workspace', label: '工作区' },
  { path: '/approvals', label: '审批队列' },
  { path: '/memory-routes', label: '记忆路由' },
  { path: '/catalog', label: 'Profile 目录' },
  { path: '/budgets', label: '预算与账本' },
  { path: '/profiles', label: '实例池与护栏' },
  { path: '/audit', label: '审计日志' },
]

const initials = computed(() => {
  const name = auth.user?.displayName || auth.user?.username || 'H'
  return name.slice(0, 1).toUpperCase()
})

async function refreshPendingCount() {
  if (!auth.isAuthenticated) {
    pendingApprovals.value = 0
    return
  }
  try {
    const res = await apiRequest<{ pending: number }>('/api/approvals/pending-count')
    pendingApprovals.value = Number(res?.pending || 0)
  } catch {
    pendingApprovals.value = 0
  }
}

onMounted(() => {
  auth.loadDemoAccounts()
  refreshPendingCount()
  window.addEventListener('hms:approvals-changed', refreshPendingCount)
})

onUnmounted(() => {
  window.removeEventListener('hms:approvals-changed', refreshPendingCount)
})

watch(() => route.path, () => {
  refreshPendingCount()
})

async function onQuickSwitch(username: string) {
  if (!username || username === auth.user?.username) return
  try {
    await auth.login(username, 'Demo@2026')
    viewRefreshKey.value += 1
    await refreshPendingCount()
    message.success(`已切换为 ${auth.user?.displayName}`)
  } catch (err) {
    message.error(err instanceof Error ? err.message : '身份切换失败')
  }
}

async function onLogout() {
  await auth.logout()
  router.push('/login')
}
</script>

<style scoped>
.top-nav {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 18px;
  margin-bottom: 22px;
  flex-wrap: wrap;
}

.brand-lockup {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  user-select: none;
}

.brand-name {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: -0.02em;
  color: var(--ink-primary);
}

.nav-segments {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.045);
  border: 1px solid rgba(15, 23, 42, 0.04);
}

.seg-tab {
  border: none;
  background: transparent;
  color: var(--ink-secondary);
  font-size: 13px;
  font-weight: 500;
  padding: 6px 15px;
  border-radius: 999px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.18s ease;
}

.pending-badge {
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--accent-ruby);
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.seg-tab:hover {
  color: var(--ink-primary);
}

.seg-tab.active {
  background: #ffffff;
  color: var(--ink-primary);
  font-weight: 600;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08), 0 1px 2px rgba(15, 23, 42, 0.04);
}

.nav-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.identity-pill {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 5px 12px 5px 6px;
  border-radius: 999px;
  border: 1px solid rgba(15, 23, 42, 0.08);
  background: rgba(255, 255, 255, 0.84);
  color: var(--ink-primary);
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s ease;
}

.identity-pill:hover {
  background: #ffffff;
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.06);
}

.avatar-dot {
  width: 24px;
  height: 24px;
  border-radius: 50%;
  background: linear-gradient(135deg, #e2e8f0, #cbd5e1);
  color: #334155;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.identity-text {
  max-width: 220px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.menu-acc-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  font-size: 13px;
}

.menu-acc-meta {
  font-size: 11px;
  color: var(--ink-muted);
}

.main-stage {
  min-height: calc(100vh - 130px);
}
</style>
