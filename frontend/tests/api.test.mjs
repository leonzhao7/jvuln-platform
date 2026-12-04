import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import axios from 'axios'
import ts from 'typescript'

const filename = new URL('../src/api/index.ts', import.meta.url)
const { outputText } = ts.transpileModule(readFileSync(filename, 'utf8'), {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
})

test('rerun sends application/json with a stage parameter with and without a hint', async () => {
  const requests = []
  const http = axios.create({ adapter: async config => {
    requests.push(config)
    return { status: 202, config, headers: {}, data: { cveId: 'CVE-2021-25641' } }
  } })
  const module = { exports: {} }
  runInNewContext(outputText, {
    exports: module.exports,
    require: name => {
      assert.equal(name, './http')
      return { http }
    },
  }, { filename: filename.pathname })

  for (const hint of [undefined, '', 'Check the supplied patch']) {
    const result = await module.exports.api.rerunTask('CVE-2021-25641', 3, hint)
    assert.equal(result.cveId, 'CVE-2021-25641')
    const request = requests.at(-1)
    assert.equal(request.url, '/analysis/CVE-2021-25641/rerun')
    assert.equal(request.params.fromStage, 3)
    assert.equal(request.headers.get('Content-Type'), 'application/json')
    assert.deepEqual(JSON.parse(request.data), hint ? { fromStage: 3, hint } : { fromStage: 3 })
  }
})
