import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import axios, { AxiosError } from 'axios'
import ts from 'typescript'

const filename = new URL('../src/api/http.ts', import.meta.url)
const { outputText } = ts.transpileModule(readFileSync(filename, 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022, esModuleInterop: true },
})

function transport(timers = {}) {
  const module = { exports: {} }
  runInNewContext(outputText, {
    exports: module.exports,
    require: name => {
      assert.equal(name, 'axios')
      return axios
    },
    MessageEvent,
    setTimeout: callback => queueMicrotask(callback),
    clearTimeout: () => {},
    ...timers,
  }, { filename: filename.pathname })
  return module.exports
}

test('loads the server policy and reads retry transient failures within its budget', async () => {
  const { http, loadHttpPolicy } = transport()
  let requests = 0
  http.defaults.adapter = async config => {
    const response = { status: 200, config, headers: {} }
    if (config.url === '/http-policy') {
      return { ...response, data: { timeoutMs: 45000, maxRetries: 1 } }
    }
    requests++
    assert.equal(config.timeout, 45000)
    throw new AxiosError('Unavailable', AxiosError.ERR_BAD_RESPONSE, config, undefined,
      { ...response, status: 503 })
  }

  await loadHttpPolicy()
  await assert.rejects(http.get('/analysis'), { message: 'Unavailable' })
  assert.equal(requests, 2)
  await assert.rejects(http.post('/analysis'), { message: 'Unavailable' })
  assert.equal(requests, 3)
})

test('progress connections stop reconnecting when the configured budget runs out', () => {
  let nextTimerId = 0
  const pending = new Map()
  const sources = []
  class FakeEventSource extends EventTarget {
    static CLOSED = 2
    readyState = 0
    constructor(url) {
      super()
      this.url = url
      sources.push(this)
    }
    close() { this.readyState = FakeEventSource.CLOSED }
    disconnect() { this.onerror(new Event('error')) }
  }
  const timers = {
    EventSource: FakeEventSource,
    setTimeout: (callback, delay) => { pending.set(++nextTimerId, { callback, delay }); return nextTimerId },
    clearTimeout: id => pending.delete(id),
  }
  const { configureHttpRetries, openEventStream } = transport(timers)
  configureHttpRetries(1)
  let disconnects = 0
  let messages = 0
  const stream = openEventStream('/analysis/id/stream', ['error'], {
    onOpen() {},
    onEvent() { messages++ },
    onDisconnect() { disconnects++ },
  })
  const [first] = sources
  assert.equal(first.url, '/api/analysis/id/stream')
  first.dispatchEvent(new MessageEvent('error', { data: '{}' }))
  assert.equal(messages, 1)
  assert.equal(disconnects, 0)

  first.disconnect()
  assert.equal(first.readyState, FakeEventSource.CLOSED)
  assert.equal(pending.size, 1)
  const [[timer, retry]] = pending.entries()
  assert.equal(retry.delay, 1000)
  pending.delete(timer)
  retry.callback()
  sources[1].disconnect()
  assert.equal(disconnects, 2)
  assert.equal(pending.size, 0)
  stream.close()
})
