import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import test from 'node:test'
import { compileScript, parse } from '@vue/compiler-sfc'
import ts from 'typescript'
import * as vue from 'vue'

// Exercise the component's actual script with its HTTP, SSE and timer boundaries replaced.
const filename = new URL('../src/views/AnalysisDetail.vue', import.meta.url)
const { descriptor } = parse(readFileSync(filename, 'utf8'), { filename: filename.pathname })
const script = compileScript(descriptor, { id: 'analysis-detail-test' })
const { outputText } = ts.transpileModule(script.content, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
})

const flush = () => new Promise(resolve => setImmediate(resolve))
const taskDetail = status => ({
  task: { cveId: 'CVE-2022-22965', status, currentStage: 4 },
  stages: [{ stageNum: 4, status, errorMsg: status === 'FAILED' ? 'Agent cancelled by user' : null }],
})

test('uses the task description for Stage 1 after report generation', t => {
  const f = fixture(t)
  f.state.detail.value = { task: { status: 'COMPLETED', description: '报告中的漏洞描述' }, stages: [] }
  f.state.stageData.value[1] = { description: 'Stage 1 原始描述' }

  assert.equal(f.state.stage1Description.value, '报告中的漏洞描述')
})

test('shows a legacy Tavily failure from Stage 1 log entries and clears it for a new run', t => {
  const f = fixture(t)
  f.state.stageData.value[1] = { pocExpFindings: [] }
  f.state.sseMessages.value = [f.state.formatSseEntry('progress', 1,
    'Tavily PoC/EXP search failed: ReadTimeoutException')]

  assert.equal(f.state.pocExpSearchStatus.value.status, 'FAILED')
  assert.equal(f.state.pocExpSearchStatus.value.errorMessage, 'ReadTimeoutException')
  assert.equal(f.state.pocExpSearchStatus.value.attempts, 0)

  f.state.sseMessages.value.push(f.state.formatSseEntry('stage_start', 1, 'Intelligence Collection'))
  assert.equal(f.state.pocExpSearchStatus.value, null)
})

test('uses the persisted search status instead of an older log failure', t => {
  const f = fixture(t)
  f.state.stageData.value[1] = {
    pocExpFindings: [], pocExpSearchStatus: { status: 'COMPLETED', attempts: 2, errorMessage: '' },
  }
  f.state.sseMessages.value = [f.state.formatSseEntry('progress', 1,
    'Tavily PoC/EXP search failed: old failure')]

  assert.equal(f.state.pocExpSearchStatus.value.status, 'COMPLETED')
  assert.equal(f.state.pocExpSearchStatus.value.attempts, 2)
})

test('shows the current search failure and attempt count while rerunning Stage 1', t => {
  const f = fixture(t)
  f.state.detail.value = { task: { status: 'RUNNING', currentStage: 1 },
    stages: [{ stageNum: 1, status: 'RUNNING' }] }
  f.state.stageData.value[1] = {
    pocExpFindings: [], pocExpSearchStatus: { status: 'COMPLETED', attempts: 1, errorMessage: '' },
  }
  f.state.sseMessages.value = [
    f.state.formatSseEntry('stage_start', 1, 'Intelligence Collection'),
    f.state.formatSseEntry('progress', 1, 'Tavily PoC/EXP search started'),
    f.state.formatSseEntry('progress', 1, 'Tavily PoC/EXP search retry 3/3'),
    f.state.formatSseEntry('progress', 1, 'Tavily PoC/EXP search failed: ReadTimeoutException'),
  ]

  assert.equal(f.state.pocExpSearchStatus.value.status, 'FAILED')
  assert.equal(f.state.pocExpSearchStatus.value.attempts, 4)
  assert.equal(f.state.pocExpSearchStatus.value.errorMessage, 'ReadTimeoutException')
})

test('clears a saved search failure when Stage 1 starts a new search', t => {
  const f = fixture(t)
  f.state.detail.value = { task: { status: 'RUNNING', currentStage: 1 },
    stages: [{ stageNum: 1, status: 'RUNNING' }] }
  f.state.stageData.value[1] = {
    pocExpFindings: [], pocExpSearchStatus: { status: 'FAILED', attempts: 4, errorMessage: 'old failure' },
  }
  f.state.sseMessages.value = [f.state.formatSseEntry('stage_start', 1, 'Intelligence Collection')]

  assert.equal(f.state.pocExpSearchStatus.value, null)
})

test('does not let a stale backend verified flag override a rejected PoC', t => {
  const f = fixture(t)
  f.state.stageData.value[4] = {
    validation: { compileOk: true, startupOk: true, pocVerified: true, pocSteps: [] },
    poc: { status: 'unverified' }, verification: { verdict: 'unverified', pocStatus: 'unverified' },
  }
  assert.equal(f.state.stage4PocVerdict.value, 'unverified')
  assert.equal(f.state.stage4PocSteps.value.length, 0)
  assert.equal(f.state.stage4PocUnverifiedAfterStartup.value, true)
})

test('only shows verified when final backend validation and independent review agree', t => {
  const f = fixture(t)
  const data = {
    poc: { status: 'verified' },
    validation: { pocVerified: true, pocExecutionOk: true },
    verification: { verdict: 'verified', pocStatus: 'verified' },
  }
  f.state.stageData.value[4] = data
  assert.equal(f.state.stage4PocVerdict.value, 'verified')
  for (const invalid of [
    { ...data, validation: { pocVerified: true, pocExecutionOk: false } },
    { ...data, verification: { verdict: 'unverified', pocStatus: 'unverified' } },
    { ...data, validation: { pocVerified: false, pocExecutionOk: true } },
    { ...data, verification: undefined },
  ]) {
    f.state.stageData.value[4] = invalid
    assert.equal(f.state.stage4PocVerdict.value, 'unverified')
  }
})

function fixture(t) {
  let serverStatus = 'RUNNING'
  let nextTimerId = 0
  const timers = new Map()
  const mounted = []
  const unmounted = []
  const sources = []
  const alerts = []
  const calls = []
  class FakeEventSource extends EventTarget {
    closed = false
    constructor(url) {
      super()
      this.url = url
      sources.push(this)
    }
    close() { this.closed = true }
    open() { this.onopen?.(new Event('open')) }
    disconnect() {
      const event = new Event('error')
      this.dispatchEvent(event)
      this.onerror?.(event)
    }
    message(type, data) {
      const event = new MessageEvent(type, { data: JSON.stringify(data) })
      this.dispatchEvent(event)
      if (type === 'error') this.onerror?.(event)
    }
  }
  const api = {
    openAnalysisStream: (cveId, handlers) => {
      const source = new FakeEventSource(`/api/analysis/${cveId}/stream`)
      source.onopen = handlers.onOpen
      source.onerror = event => {
        if (!(event instanceof MessageEvent)) handlers.onDisconnect()
      }
      for (const type of ['stage_start', 'stage_done', 'progress', 'pipeline_done', 'error']) {
        source.addEventListener(type, event => {
          if (event instanceof MessageEvent) handlers.onEvent(type, event)
        })
      }
      return source
    },
    getTask: async () => taskDetail(serverStatus),
    cancelTask: async () => { calls.push('cancel'); serverStatus = 'FAILED'; return { cancelled: true } },
    rerunTask: async () => { serverStatus = 'PENDING' },
    getIntelligence: async () => ({}),
    getPatch: async () => ({}),
    getReasoning: async () => ({}),
    getArtifacts: async () => { calls.push('artifacts'); return { checkpoint: 'preserved' } },
    getReport: async () => ({ markdown: '' }),
    getDiff: async () => ({ diff: '' }),
    getPipelineLog: async () => serverStatus === 'RUNNING' ? [] : [{
      type: 'pipeline_done', stageNum: 0, message: 'Cancelled by user',
    }],
  }
  const modules = {
    vue: { ...vue, onMounted: callback => mounted.push(callback), onUnmounted: callback => unmounted.push(callback) },
    'vue-router': { useRoute: () => ({ params: { cveId: 'CVE-2022-22965' } }), useRouter: () => ({ push() {} }) },
    '../api': { api },
    'element-plus': { ElMessage: {
      error: message => alerts.push(message), success() {}, warning() {},
    } },
    '../components/DiffViewer.vue': {},
    '../components/PocExpFindings.vue': {},
    '../i18n': { useI18n: () => ({ t: key => key, array: () => ['Intel', 'Patch', 'Reason', 'Artifacts', 'Report'], locale: vue.ref('zh-CN') }) },
    '../cwe': { cweName() {} },
    marked: { marked: { parse: text => text }, Renderer: class {} },
    'lucide-vue-next': {},
    'highlight.js/lib/core': { registerLanguage() {} },
  }
  const module = { exports: {} }
  runInNewContext(outputText, {
    exports: module.exports,
    require: name => {
      if (name in modules) return modules[name]
      if (name.startsWith('highlight.js/lib/languages/')) return {}
      throw new Error(`Unexpected component import: ${name}`)
    },
    setInterval: callback => { const id = ++nextTimerId; timers.set(id, callback); return id },
    clearInterval: id => timers.delete(id),
  }, { filename: filename.pathname })
  const state = module.exports.default.setup({}, { expose() {} })
  let disposed = false
  const dispose = () => {
    if (disposed) return
    disposed = true
    for (const callback of unmounted) callback()
  }
  t.after(dispose)
  return {
    state, api, sources, alerts, calls, timers, dispose,
    get serverStatus() { return serverStatus },
    set serverStatus(status) { serverStatus = status },
    mount: async () => { for (const callback of mounted) await callback() },
    tick: async () => { for (const callback of [...timers.values()]) callback(); await flush() },
  }
}

test('shows a rejected rerun without starting a progress stream', async t => {
  const f = fixture(t)
  f.api.rerunTask = async () => { throw { response: { status: 415 } } }

  assert.equal(await f.state.rerun(3), false)
  assert.deepEqual(f.alerts, ['analysis.rerunUnsupportedRequest'])
  assert.equal(f.sources.length, 0)
  assert.equal(f.timers.size, 0)
})

test('marks a failed stage completion as an error in saved and live logs', async t => {
  const records = [
    { type: 'stage_start', stageNum: 3, message: 'Vulnerability Reasoning' },
    { type: 'stage_done', stageNum: 3, message: 'completed' },
    { type: 'stage_start', stageNum: 4, message: 'Artifact Generation' },
    { type: 'stage_done', stageNum: 4, message: 'failed: PoC verification failed: no impact evidence' },
  ]
  for (const live of [false, true]) {
    const f = fixture(t)
    f.serverStatus = live ? 'RUNNING' : 'FAILED'
    f.api.getPipelineLog = async () => live ? [] : records
    await f.mount()
    if (live) {
      for (const { type, ...event } of records) f.sources[0].message(type, event)
      await flush()
    }

    const [reasoning, artifacts] = f.state.terminalGroups.value
    assert.equal(reasoning.hasError, false)
    assert.match(reasoning.entries[0].formatted, /^\[OK\]/)
    assert.equal(artifacts.hasError, true)
    assert.match(artifacts.entries[0].formatted, /^\[ERR\].*no impact evidence$/)
  }
})

test('shows an unverified PoC separately from a build or startup failure', async t => {
  const f = fixture(t)
  f.serverStatus = 'FAILED'
  f.api.getArtifacts = async () => ({
    poc: { status: 'unverified' },
    validation: { compileOk: true, startupOk: true, pocVerified: false },
  })
  await f.mount()

  assert.equal(f.state.stage4Failed.value, true)
  assert.equal(f.state.stage4PocVerdict.value, 'unverified')
  assert.equal(f.state.stage4PocUnverifiedAfterStartup.value, true)

  f.state.stageData.value[4].validation.startupOk = false
  assert.equal(f.state.stage4PocUnverifiedAfterStartup.value, false)
})

test('cancel refreshes a completed cancellation when its SSE notification is missing', async t => {
  const f = fixture(t)
  await f.mount()
  await f.state.cancelTask()

  assert.equal(f.calls.filter(call => call === 'cancel').length, 1)
  assert.equal(f.state.task.value.status, 'FAILED')
  assert.equal(f.state.analysisActive.value, false)
  assert.equal(f.state.cancelling.value, false)
  assert.equal(f.sources[0].closed, true)
  assert.equal(f.timers.size, 0)
  assert.equal(f.state.stageData.value[4].checkpoint, 'preserved')
  assert.equal(f.state.sseMessages.value.at(-1).message, 'Cancelled by user')
})

test('keeps cancellation pending until the backend stops, then settles without SSE', async t => {
  const f = fixture(t)
  await f.mount()
  f.api.cancelTask = async () => ({ cancelled: true })
  await f.state.cancelTask()

  assert.equal(f.state.cancelling.value, true)
  assert.equal(f.state.analysisActive.value, true)
  f.serverStatus = 'FAILED'
  await f.tick()

  assert.equal(f.state.task.value.status, 'FAILED')
  assert.equal(f.state.cancelling.value, false)
  assert.equal(f.state.analysisActive.value, false)
  assert.equal(f.timers.size, 0)
})

test('retains cancellation controls across a transport error and lets SSE reconnect', async t => {
  const f = fixture(t)
  await f.mount()
  f.sources[0].disconnect()
  await flush()

  assert.equal(f.state.sseActive.value, false)
  assert.equal(f.state.analysisActive.value, true)
  assert.equal(f.state.task.value.status, 'RUNNING')
  assert.equal(f.sources[0].closed, false)
  assert.equal(f.timers.size, 1)
  assert.equal(f.state.sseMessages.value.length, 0)
  assert.deepEqual(f.alerts, [])
  f.sources[0].open()
  assert.equal(f.state.sseActive.value, true)
  await f.state.cancelTask()
  assert.equal(f.state.analysisActive.value, false)
})

test('retries status requests after an accepted cancellation and a temporary HTTP failure', async t => {
  const f = fixture(t)
  await f.mount()
  const getTask = f.api.getTask
  let failNext = true
  f.api.getTask = async () => {
    if (failNext) { failNext = false; throw new Error('temporary network failure') }
    return getTask()
  }
  await f.state.cancelTask()

  assert.equal(f.state.cancelling.value, true)
  assert.equal(f.timers.size, 1)
  await f.tick()
  assert.equal(f.state.task.value.status, 'FAILED')
  assert.equal(f.state.cancelling.value, false)
  assert.equal(f.timers.size, 0)
  assert.deepEqual(f.alerts, [])
})

test('polling detects normal completion when no final event arrives', async t => {
  const f = fixture(t)
  await f.mount()
  f.serverStatus = 'COMPLETED'
  await f.tick()

  assert.equal(f.state.task.value.status, 'COMPLETED')
  assert.equal(f.state.analysisActive.value, false)
  assert.equal(f.sources[0].closed, true)
  assert.equal(f.timers.size, 0)
})

test('handles server error messages separately from connection errors', async t => {
  const f = fixture(t)
  await f.mount()
  f.serverStatus = 'FAILED'
  f.sources[0].message('error', { stageNum: 4, message: 'Validation failed' })
  await flush()

  assert.deepEqual(f.alerts, ['Validation failed'])
  assert.equal(f.state.task.value.status, 'FAILED')
  assert.equal(f.state.analysisActive.value, false)
  assert.equal(f.sources[0].closed, true)
})

test('an older status response cannot restore RUNNING after cancellation', async t => {
  const f = fixture(t)
  await f.mount()
  const getTask = f.api.getTask
  let resolveOld
  f.api.getTask = () => new Promise(resolve => { resolveOld = resolve })
  const oldLoad = f.state.load()
  f.api.getTask = getTask
  await f.state.cancelTask()
  resolveOld(taskDetail('RUNNING'))
  await oldLoad

  assert.equal(f.state.task.value.status, 'FAILED')
  assert.equal(f.state.analysisActive.value, false)
  assert.equal(f.timers.size, 0)
})

test('unmount stops polling and ignores an outstanding status response', async t => {
  const f = fixture(t)
  await f.mount()
  const artifactCalls = f.calls.length
  let resolveStatus
  f.api.getTask = () => new Promise(resolve => { resolveStatus = resolve })
  await f.tick()
  f.dispose()
  resolveStatus(taskDetail('FAILED'))
  await flush()

  assert.equal(f.timers.size, 0)
  assert.equal(f.sources[0].closed, true)
  assert.equal(f.state.task.value.status, 'RUNNING')
  assert.equal(f.calls.length, artifactCalls)
})
