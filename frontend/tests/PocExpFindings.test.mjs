import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import test from 'node:test'
import { compileScript, parse } from '@vue/compiler-sfc'
import ts from 'typescript'
import * as vue from 'vue'
import { renderToString } from '@vue/server-renderer'

function evaluate(source, modules = {}) {
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  })
  const module = { exports: {} }
  runInNewContext(outputText, {
    URL,
    exports: module.exports,
    require: name => {
      assert.ok(name in modules, `Unexpected import: ${name}`)
      return modules[name]
    },
  })
  return module.exports.default
}

const messages = evaluate(readFileSync(new URL('../src/locales/en-US.ts', import.meta.url), 'utf8'))
const filename = new URL('../src/components/PocExpFindings.vue', import.meta.url)
const { descriptor } = parse(readFileSync(filename, 'utf8'), { filename: filename.pathname })
const script = compileScript(descriptor, { id: 'poc-exp-findings-test', inlineTemplate: true })
const component = evaluate(script.content, {
  vue,
  '../i18n': { useI18n: () => ({ t: (key, variables = {}) => {
    const text = key.split('.').reduce((value, field) => value[field], messages)
    return text.replace(/\{(\w+)\}/g, (_, field) => variables[field])
  } }) },
  'lucide-vue-next': { Bomb: { render: () => vue.h('svg') } },
})

const render = async (findings, searchStatus) => {
  const app = vue.createSSRApp(component, { findings, searchStatus })
  app.component('ElTag', { setup: (_, { slots }) => () => vue.h('span', slots.default?.()) })
  return renderToString(app)
}

test('shows failed GitHub downloads alongside extracted and directly downloaded pages', async () => {
  const html = await render([
    { title: 'Public GitHub PoC', url: 'https://github.com/example/poc', source: 'TAVILY_POC',
      status: 'FAILED', errorMessage: '415 Unsupported Media Type', searchExcerpt: 'A public project' },
    { title: 'Reproduction article', url: 'https://example.org/article', source: 'TAVILY_POC',
      status: 'EXTRACTED', summary: 'Extracted reproduction steps' },
    { title: 'Full reproduction page', url: 'https://example.org/full-page', source: 'TAVILY_POC',
      status: 'FETCHED', summary: 'Saved after MinerU rejected the URL' },
  ])

  assert.match(html, /Tavily PoC\/EXP Search Results/)
  assert.match(html, /3 results · 0 repositories downloaded · 2 pages saved · 1 retrieval failures/)
  assert.match(html, /https:\/\/github.com\/example\/poc/)
  assert.match(html, /Public GitHub PoC/)
  assert.match(html, /Retrieval failed/)
  assert.match(html, /415 Unsupported Media Type/)
  assert.match(html, /Reproduction article/)
  assert.match(html, /Page extracted/)
  assert.match(html, /Full reproduction page/)
  assert.match(html, /Full page saved/)
})

test('keeps tasks without Tavily findings compatible', async () => {
  assert.doesNotMatch(await render([]), /Tavily PoC\/EXP Search Results/)
})

test('shows an exhausted search failure even when no references were collected', async () => {
  const html = await render([], { status: 'FAILED', attempts: 4, errorMessage: 'ReadTimeoutException' })

  assert.match(html, /role="alert"/)
  assert.match(html, /Tavily PoC\/EXP search failed/)
  assert.match(html, /Search attempted 4 time\(s\)/)
  assert.match(html, /ReadTimeoutException/)
  assert.match(html, /Rerun Stage 1 to search again/)
  assert.doesNotMatch(html, /0 results/)
})

test('shows an empty successful search without a failure alert', async () => {
  const html = await render([], { status: 'COMPLETED', attempts: 1, errorMessage: '' })

  assert.match(html, /search completed without finding public PoC\/EXP references/)
  assert.doesNotMatch(html, /role="alert"/)
})

test('shows skipped searches separately when credentials are missing', async () => {
  const html = await render([], { status: 'NOT_CONFIGURED', attempts: 0, errorMessage: '' })

  assert.match(html, /Tavily search was skipped/)
  assert.doesNotMatch(html, /role="alert"/)
})
