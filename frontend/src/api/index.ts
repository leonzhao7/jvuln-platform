import { configureHttpRetries, http, openEventStream } from './http'

export interface CveTask {
  id: number
  cveId: string
  status: 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED'
  currentStage: number
  artifact: string | null
  cvssScore: number | null
  cweId: string | null
  description: string | null
  workspacePath: string
  createdAt: string
  updatedAt: string
}

export interface StageRecord {
  id: number
  cveId: string
  stageNum: number
  stageName: string
  status: 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'SKIPPED'
  startedAt: string | null
  finishedAt: string | null
  errorMsg: string | null
}

export interface LlmLogSummary {
  id: number
  startedAt: string
  durationMs: number
  cveId: string | null
  model: string | null
  endpoint: string
  streaming: boolean
  httpStatus: number | null
  outcome: 'COMPLETED' | 'FAILED' | 'CANCELLED'
  errorType: string | null
  requestTokens: number | null
  responseTokens: number | null
  cachedTokens: number | null
}

export interface LlmLogDetail extends LlmLogSummary {
  requestBody: string
  responseBody: string | null
  responseTruncated: boolean
}

export interface TaskDetail {
  task: CveTask
  stages: StageRecord[]
}

export interface PocExpFinding {
  title: string
  url: string
  source: string
  summary: string
  searchExcerpt: string
  status: string
  errorMessage: string
  contentPath: string
  repositoryPath: string
  manifestPath: string
}

export interface PocExpSearchStatus {
  status: 'COMPLETED' | 'FAILED' | 'NOT_CONFIGURED'
  attempts: number
  errorMessage: string
}

export const api = {
  openAnalysisStream: (cveId: string, handlers: Parameters<typeof openEventStream>[2]) =>
    openEventStream(`/analysis/${encodeURIComponent(cveId)}/stream`,
      ['stage_start', 'stage_done', 'progress', 'pipeline_done', 'error'], handlers),

  listTasks: () => http.get<CveTask[]>('/analysis').then(r => r.data),

  submitTask: (cveId: string) =>
    http.post<{ cveId: string; status: string }>('/analysis', { cveId }).then(r => r.data),

  getTask: (cveId: string) =>
    http.get<TaskDetail>(`/analysis/${cveId}`).then(r => r.data),

  deleteTask: (cveId: string) => http.delete(`/analysis/${cveId}`),

  rerunTask: (cveId: string, fromStage?: number, hint?: string) =>
    http.post(`/analysis/${cveId}/rerun`, {
      ...(fromStage === undefined ? {} : { fromStage }),
      ...(hint ? { hint } : {}),
    }, { params: { fromStage } }).then(r => r.data),

  cancelTask: (cveId: string) =>
    http.post(`/analysis/${cveId}/cancel`).then(r => r.data),

  uploadVulnDemo: (cveId: string, file: File) => {
    const form = new FormData()
    form.append('file', file)
    return http.post(`/analysis/${cveId}/upload-vulndemo`, form).then(r => r.data)
  },

  getIntelligence: (cveId: string) =>
    http.get(`/analysis/${cveId}/intelligence`).then(r => r.data),

  getPatch: (cveId: string) =>
    http.get(`/analysis/${cveId}/patch`).then(r => r.data),

  getStageJson: (cveId: string, stageNum: number) =>
    http.get(`/analysis/${cveId}/stages/${stageNum}/json`).then(r => r.data),

  getDiff: (cveId: string) =>
    http.get<{ diff: string }>(`/analysis/${cveId}/diff`).then(r => r.data),

  getCodeAnalysis: (cveId: string) =>
    http.get(`/analysis/${cveId}/code-analysis`).then(r => r.data),

  getReasoning: (cveId: string) =>
    http.get(`/analysis/${cveId}/reasoning`).then(r => r.data),

  getReport: (cveId: string) =>
    http.get<{ markdown: string }>(`/analysis/${cveId}/report`).then(r => r.data),

  getArtifacts: (cveId: string) =>
    http.get(`/analysis/${cveId}/artifacts`).then(r => r.data),

  getArtifactFile: (cveId: string, path: string) =>
    http.get<{ path: string; content: string }>(`/analysis/${cveId}/artifacts/file`, { params: { path } }).then(r => r.data),

  downloadArtifacts: (cveId: string) =>
    http.get(`/analysis/${cveId}/artifacts/download`, { responseType: 'blob' }).then(r => r.data as Blob),

  getTranscript: (cveId: string) =>
    http.get<TranscriptEvent[]>(`/analysis/${cveId}/transcript`).then(r => r.data),

  getPipelineLog: (cveId: string) =>
    http.get<PipelineLogEntry[]>(`/analysis/${cveId}/pipeline-log`).then(r => r.data),

  listLlmLogs: (page: number, size: number, signal: AbortSignal) =>
    http.get<{ items: LlmLogSummary[]; total: number }>('/logs/llm', { params: { page, size }, signal }).then(r => r.data),

  getLlmLog: (id: number, signal: AbortSignal) =>
    http.get<LlmLogDetail>(`/logs/llm/${id}`, { signal }).then(r => r.data),

  listLlmConfigs: () => http.get<LlmConfig[]>('/config/llm').then(r => r.data),
  createLlmConfig: (cfg: Omit<LlmConfig, 'id' | 'active'>) => http.post<LlmConfig>('/config/llm', cfg).then(r => r.data),
  updateLlmConfig: (id: number, cfg: Partial<LlmConfig>) => http.put<LlmConfig>(`/config/llm/${id}`, cfg).then(r => r.data),
  deleteLlmConfig: (id: number) => http.delete(`/config/llm/${id}`),
  activateLlmConfig: (id: number) => http.post<LlmConfig>(`/config/llm/${id}/activate`).then(r => r.data),
  testLlmConfig: (id: number) =>
    http.post<{ ok: boolean; model?: string; response?: string; tokens?: string; error?: string }>(`/config/llm/${id}/test`).then(r => r.data),

  // Java Profiles
  listJavaProfiles: () => http.get<JavaProfile[]>('/config/java-profiles').then(r => r.data),
  createJavaProfile: (p: Omit<JavaProfile, 'id' | 'isDefault'>) => http.post<JavaProfile>('/config/java-profiles', p).then(r => r.data),
  updateJavaProfile: (id: number, p: Partial<JavaProfile>) => http.put<JavaProfile>(`/config/java-profiles/${id}`, p).then(r => r.data),
  deleteJavaProfile: (id: number) => http.delete(`/config/java-profiles/${id}`),
  setDefaultJavaProfile: (id: number) => http.post<JavaProfile>(`/config/java-profiles/${id}/set-default`).then(r => r.data),

  // Proxy Settings
  getProxySettings: () => http.get<ProxySettings>('/config/proxy').then(r => r.data),
  updateProxySettings: (s: ProxySettings) => http.put<ProxySettings>('/config/proxy', s).then(r => {
    configureHttpRetries(r.data.httpMaxRetries)
    return r.data
  }),
  testProxy: (s: Pick<ProxySettings, 'proxyType' | 'proxyHost' | 'proxyPort'>) =>
    http.post<{ ok: boolean; message?: string; error?: string }>('/config/proxy/test', s).then(r => r.data),

  // PoC/EXP service credentials
  getPocExpCredentials: () =>
    http.get<PocExpCredentialStatus>('/config/poc-exp-credentials').then(r => r.data),
  updatePocExpCredentials: (credentials: PocExpCredentialUpdate) =>
    http.put<PocExpCredentialStatus>('/config/poc-exp-credentials', credentials).then(r => r.data),
}

export interface LlmConfig {
  id?: number
  name: string
  baseUrl: string
  apiKey: string
  model: string
  endpoint: '/v1/chat/completions' | '/v1/responses' | '/v1/messages'
  userAgent: string
  active: boolean
}

export interface JavaProfile {
  id?: number
  name: string
  javaVersion: string
  javaHome: string
  springBootVersion: string
  mavenJavaVersion: string
  syntaxConstraints: string
  isDefault: boolean
}

export interface ProxySettings {
  id?: number
  proxyType: 'NONE' | 'SOCKS5' | 'SOCKS4' | 'HTTP'
  proxyHost: string | null
  proxyPort: number | null
  proxyScope: string
  llmProxyType: ProxySettings['proxyType'] | 'INHERIT' | null
  llmProxyHost: string | null
  llmProxyPort: number | null
  urlConnectTimeout: number
  urlReadTimeout: number
  llmConnectTimeout: number | null
  llmTimeout: number
  httpMaxRetries: number
  llmMaxRetries: number
}

export interface PocExpCredentialStatus {
  tavilyConfigured: boolean
  tavilySource: 'database' | 'environment' | 'missing'
  mineruConfigured: boolean
  mineruSource: 'database' | 'environment' | 'missing'
}

export interface PocExpCredentialUpdate {
  tavilyApiKey: string
  mineruApiToken: string
  clearTavily: boolean
  clearMineru: boolean
}

export interface TranscriptEvent {
  ts: number
  turn: number
  type: 'assistant' | 'directive' | 'tool_results' | 'compact'
  phase: string
  payload: any
}

export interface PipelineLogEntry {
  type: string
  stageNum: number
  message: string
  timestamp: number
}
