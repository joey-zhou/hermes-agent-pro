import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { apiRequest, getToken, setToken, type DemoAccount, type UserContext } from '../api/client'

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string>(getToken())
  const user = ref<UserContext | null>(null)
  const demoAccounts = ref<DemoAccount[]>([])

  const isAuthenticated = computed(() => Boolean(token.value && user.value))
  const isOrgAdmin = computed(() => user.value?.role === 'ORG_ADMIN')

  async function fetchMe(): Promise<boolean> {
    if (!token.value) {
      user.value = null
      return false
    }
    try {
      user.value = await apiRequest<UserContext>('/api/auth/me')
      return true
    } catch {
      clearSession()
      return false
    }
  }

  async function loadDemoAccounts(): Promise<void> {
    try {
      demoAccounts.value = await apiRequest<DemoAccount[]>('/api/auth/demo-accounts')
    } catch {
      demoAccounts.value = []
    }
  }

  async function login(username: string, password: string): Promise<UserContext> {
    const res = await apiRequest<{ token: string; user: UserContext }>('/api/auth/login', {
      method: 'POST',
      body: JSON.stringify({ username, password }),
    })
    token.value = res.token
    setToken(res.token)
    user.value = res.user
    return res.user
  }

  async function logout(): Promise<void> {
    try {
      if (token.value) {
        await apiRequest('/api/auth/logout', { method: 'POST' })
      }
    } finally {
      clearSession()
    }
  }

  function clearSession(): void {
    token.value = ''
    user.value = null
    setToken('')
  }

  return {
    token,
    user,
    demoAccounts,
    isAuthenticated,
    isOrgAdmin,
    fetchMe,
    loadDemoAccounts,
    login,
    logout,
    clearSession,
  }
})
