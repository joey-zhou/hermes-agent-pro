import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '../stores/auth'
import LoginView from '../views/LoginView.vue'
import ProfilesView from '../views/ProfilesView.vue'
import BudgetsView from '../views/BudgetsView.vue'
import WorkspaceView from '../views/WorkspaceView.vue'
import ApprovalsView from '../views/ApprovalsView.vue'
import AuditView from '../views/AuditView.vue'
import MemoryRoutesView from '../views/MemoryRoutesView.vue'
import CatalogView from '../views/CatalogView.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/login', name: 'login', component: LoginView, meta: { public: true } },
    { path: '/', redirect: '/workspace' },
    { path: '/profiles', name: 'profiles', component: ProfilesView },
    { path: '/memory-routes', name: 'memory-routes', component: MemoryRoutesView },
    { path: '/catalog', name: 'catalog', component: CatalogView },
    { path: '/budgets', name: 'budgets', component: BudgetsView },
    { path: '/workspace', name: 'workspace', component: WorkspaceView },
    { path: '/approvals', name: 'approvals', component: ApprovalsView },
    { path: '/audit', name: 'audit', component: AuditView },
  ],
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.user && auth.token) {
    await auth.fetchMe()
  }
  if (!to.meta.public && !auth.isAuthenticated) {
    return { path: '/login' }
  }
  if (to.path === '/login' && auth.isAuthenticated) {
    return { path: '/workspace' }
  }
  return true
})

export default router
