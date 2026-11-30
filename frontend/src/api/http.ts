import axios, { type InternalAxiosRequestConfig } from 'axios'

const baseURL = '/api'
const defaultTimeout = 300000
let maxRetries = 3

export function configureHttpRetries(retries: number) {
  if (Number.isInteger(retries) && retries >= 0 && retries <= 10) {
    maxRetries = retries
  }
}

function retryDelay(retry: number) {
  return Math.min(1000 * 2 ** (retry - 1), 10000)
}

type RetriableRequest = InternalAxiosRequestConfig & { retryCount?: number; retryLimit?: number }

export const http = axios.create({ baseURL, timeout: defaultTimeout })
http.interceptors.request.use((config: RetriableRequest) => {
  config.retryLimit ??= maxRetries
  return config
}, undefined, { synchronous: true })

http.interceptors.response.use(undefined, async (error: unknown) => {
  if (!axios.isAxiosError(error)) throw error
  const config: RetriableRequest | undefined = error.config
  const method = config?.method?.toLowerCase()
  if (!config || config.signal?.aborted || !method || !['get', 'head', 'options'].includes(method)) throw error

  const status = error.response?.status
  const transient = status === undefined
    ? ['ERR_NETWORK', 'ECONNABORTED', 'ETIMEDOUT'].includes(error.code ?? '')
    : status === 408 || status === 429 || (status >= 500 && status < 600)
  const retry = (config.retryCount ?? 0) + 1
  if (!transient || retry > (config.retryLimit ?? 0)) throw error

  config.retryCount = retry
  await new Promise(resolve => setTimeout(resolve, retryDelay(retry)))
  return http.request(config)
})

export async function loadHttpPolicy() {
  // The policy request has a bounded bootstrap window before server settings are known.
  const request = { method: 'get', url: '/http-policy', timeout: 5000, retryLimit: 0 }
  const { data } = await http.request<{ timeoutMs: number; maxRetries: number }>(request)
  if (Number.isInteger(data?.timeoutMs) && data.timeoutMs > 0) http.defaults.timeout = data.timeoutMs
  configureHttpRetries(data?.maxRetries)
}

export function openEventStream(path: string, eventTypes: string[], handlers: {
  onOpen: () => void
  onEvent: (type: string, event: MessageEvent) => void
  onDisconnect: () => void
}) {
  let source: EventSource | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let retries = 0
  const timeout = http.defaults.timeout ?? defaultTimeout
  const retryLimit = maxRetries
  let closed = false

  function closeSource() {
    clearTimeout(timer)
    source?.close()
    source = null
  }

  function connect() {
    if (closed) return
    const current = new EventSource(baseURL + path)
    source = current

    function disconnect(canRetry: boolean) {
      if (closed || source !== current) return
      closeSource()
      handlers.onDisconnect()
      if (!closed && canRetry && retries < retryLimit) {
        timer = setTimeout(connect, retryDelay(++retries))
      }
    }

    timer = setTimeout(() => disconnect(true), timeout)
    current.onopen = () => {
      if (source !== current) return
      clearTimeout(timer)
      handlers.onOpen()
    }
    for (const type of eventTypes) {
      current.addEventListener(type, event => {
        if (source === current && event instanceof MessageEvent) handlers.onEvent(type, event)
      })
    }
    current.onerror = event => {
      if (!(event instanceof MessageEvent)) disconnect(current.readyState !== EventSource.CLOSED)
    }
  }

  connect()
  return {
    close() {
      closed = true
      closeSource()
    },
  }
}
