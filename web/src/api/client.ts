export interface ApiResponse<T> {
  success: boolean
  code: string
  message: string
  data: T
  timestamp: string
}

export class HttpApiError extends Error {
  status: number
  code: string

  constructor(status: number, code: string, message: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

export interface UserContext {
  userId: string
  username: string
  displayName: string
  tenantId: string
  deptId: string
  profileId: number | null
  role: 'ORG_ADMIN' | 'BUILDER' | 'MEMBER'
}

export interface DemoAccount {
  username: string
  displayName: string
  tenantId: string
  deptId: string
  role: 'ORG_ADMIN' | 'BUILDER' | 'MEMBER'
}

export interface ProfileView {
  id: number
  tenantId: string
  deptId: string
  deptName: string
  profileCode: string
  runtimeMode: 'PROCESS_PROFILE' | 'DOCKER_CONTAINER'
  containerId: string | null
  endpointUrl: string
  hostPort: number
  mountPath: string
  status: string
  allowedSkillsJson: string
  allowedMcpsJson: string
  defaultModel: string
  createdAt: string
  updatedAt: string
}

export interface DepartmentBudgetView {
  id: number
  tenantId: string
  deptId: string
  profileId: number
  keyName: string
  keyPrefix: string
  dailyBudgetUsd: number
  monthlyBudgetUsd: number
  dailyBudgetCny: number
  monthlyBudgetCny: number
  dailySpentUsd: number
  dailySpentCny: number
  monthlySpentUsd: number
  monthlySpentCny: number
  softAlertRatio: number
  breakerStatus: 'OK' | 'SOFT_ALERT' | 'CIRCUIT_OPEN'
  status: string
}

export interface UsageLedgerRow {
  id: number
  requestId: string
  tenantId: string
  deptId: string
  profileId: number
  virtualKeyId: number
  userId: string | null
  provider: string
  model: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
  costUsd: number
  costCny: number
  status: string
  latencyMs: number
  createdAt: string
}

export interface AuditEventRow {
  id: number
  eventId: string
  tenantId: string
  deptId: string | null
  userId: string | null
  profileId: number | null
  eventType: string
  model: string | null
  promptTokens: number
  completionTokens: number
  totalTokens: number
  costUsd: number
  costCny: number
  guardVerdict: string
  approvalTicketId: string | null
  httpStatus: number
  latencyMs: number
  summary: string
  createdAt: string
}

export interface ShieldModelStatus {
  repoId: string
  huggingfaceUrl: string
  license: string
  mountDir: string
  modelFile: string
  tokenizerFile: string
  modelPresent: boolean
  tokenizerPresent: boolean
  enabled: boolean
  mode: 'AUDIT_ONLY' | 'REQUIRE_APPROVAL' | 'BLOCK'
  readyForInference: boolean
  blockThreshold: number
  approvalThreshold: number
  piiRedactionEnabled?: boolean
}

export interface ApprovalTicket {
  ticketId: string
  tenantId: string
  deptId: string
  profileId: number
  requesterUserId: string
  toolName: string
  argsJson: string
  riskLevel: string
  riskReason: string
  status: 'SELF_CONFIRM' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'CANCELLED'
  reviewerId: string | null
  reviewComment: string | null
  createdAt: string
  reviewedAt: string | null
  expiresAt: string | null
}

export interface ApprovalReviewOutcome {
  ticket: ApprovalTicket
  resumedReply: string | null
  exemption24hGranted?: boolean
}

export interface ImIntegrationStatus {
  feishuEnabled: boolean
  wecomEnabled: boolean
}

export interface WorkspaceChatResponse {
  profileId: number
  profileCode: string
  deptId: string
  deptName: string
  sessionId: string
  model: string
  reply: string
  promptTokens: number
  completionTokens: number
  latencyMs: number
  guardVerdict: string
  status?: 'COMPLETED' | 'SELF_CONFIRM' | 'PENDING_APPROVAL'
  approvalTicketId?: string | null
  riskReason?: string | null
  expiresAt?: string | null
  piiRedactedCount?: number
}

const TOKEN_STORAGE_KEY = 'hms_pro_token'

export function getToken(): string {
  return localStorage.getItem(TOKEN_STORAGE_KEY) || ''
}

export function setToken(token: string): void {
  if (token) {
    localStorage.setItem(TOKEN_STORAGE_KEY, token)
  } else {
    localStorage.removeItem(TOKEN_STORAGE_KEY)
  }
}

export async function apiRequest<T>(path: string, init: RequestInit = {}): Promise<T> {
  const token = getToken()
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    ...(init.headers as Record<string, string> | undefined),
  }
  if (token) {
    headers.Authorization = `Bearer ${token}`
  }
  const resp = await fetch(path, { ...init, headers })
  const text = await resp.text()
  let parsed: ApiResponse<T> | null = null
  try {
    parsed = text ? (JSON.parse(text) as ApiResponse<T>) : null
  } catch {
    parsed = null
  }

  if (!resp.ok || (parsed && !parsed.success)) {
    const code = parsed?.code || `HTTP_${resp.status}`
    const msg = parsed?.message || text || `请求失败 (${resp.status})`
    throw new HttpApiError(resp.status, code, msg)
  }
  return (parsed ? parsed.data : undefined) as T
}
