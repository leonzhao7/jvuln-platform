<script setup lang="ts">
import { computed } from 'vue'
import type { PocExpFinding, PocExpSearchStatus } from '../api'
import { useI18n } from '../i18n'
import { Bomb } from 'lucide-vue-next'

const props = defineProps<{
  findings: PocExpFinding[]
  searchStatus?: PocExpSearchStatus | null
  advisoryUrls?: string[]
}>()
const { t } = useI18n()

const parseReferenceUrl = (value: string) => {
  try {
    return new URL(value)
  } catch {
    return null
  }
}

const referenceKey = (url: URL) => `${url.host}${url.pathname.replace(/\/+$/, '')}${url.search}`

const displayedFindings = computed(() => {
  const knownAdvisories = new Set((props.advisoryUrls ?? []).map(parseReferenceUrl)
    .filter(url => url !== null).map(referenceKey))
  return props.findings.filter(finding => {
    if (finding.status === 'ADVISORY_NOT_ARCHIVED') return false
    const url = parseReferenceUrl(finding.url)
    if (!url) return true
    if (knownAdvisories.has(referenceKey(url))) return false

    const { hostname, pathname } = url
    if (hostname === 'github.com') {
      return !/^\/(?:advisories|[^/]+\/[^/]+\/security\/advisories)(?:\/|$)/i.test(pathname)
    }
    if (hostname === 'nvd.nist.gov') return !pathname.startsWith('/vuln/detail/')
    if (hostname === 'osv.dev') return !pathname.startsWith('/vulnerability/')
    if (hostname === 'cve.org' || hostname === 'www.cve.org') return !/^\/CVERecord\/?$/i.test(pathname)
    return true
  })
})

const summary = computed(() => ({
  total: displayedFindings.value.length,
  downloaded: displayedFindings.value.filter(f => f.status === 'DOWNLOADED').length,
  extracted: displayedFindings.value.filter(f => f.status === 'EXTRACTED' || f.status === 'FETCHED').length,
  failed: displayedFindings.value.filter(f => f.status === 'FAILED').length,
}))

const statusType = (status: string) => {
  if (status === 'DOWNLOADED' || status === 'EXTRACTED' || status === 'FETCHED') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'MINERU_NOT_CONFIGURED') return 'warning'
  return 'info'
}

const statusLabel = (status: string) => {
  const known = ['DISCOVERED', 'DOWNLOADED', 'EXTRACTED', 'FETCHED', 'FAILED', 'MINERU_NOT_CONFIGURED']
  return known.includes(status) ? t(`analysis.pocExp.status.${status}`) : status
}
</script>

<template>
  <section v-if="findings.length || searchStatus" class="jv-poc-findings">
    <div class="jv-section-label">{{ t('analysis.pocExp.title') }}</div>
    <div v-if="searchStatus?.status === 'FAILED'" class="jv-poc-search-failure" role="alert">
      <strong>{{ t('analysis.pocExp.searchFailed') }}</strong>
      <p v-if="searchStatus.attempts > 0">{{ t('analysis.pocExp.searchAttempts', { attempts: searchStatus.attempts }) }}</p>
      <p v-if="searchStatus.errorMessage">{{ searchStatus.errorMessage }}</p>
      <p>{{ t('analysis.pocExp.searchRetryHint') }}</p>
    </div>
    <p v-else-if="searchStatus?.status === 'NOT_CONFIGURED'" class="jv-poc-summary">
      {{ t('analysis.pocExp.searchNotConfigured') }}
    </p>
    <p v-else-if="findings.length && !displayedFindings.length" class="jv-poc-summary">
      {{ t('analysis.pocExp.advisoriesOnly') }}
    </p>
    <p v-else-if="searchStatus?.status === 'COMPLETED' && !findings.length" class="jv-poc-summary">
      {{ t('analysis.pocExp.searchEmpty') }}
    </p>
    <p v-if="displayedFindings.length" class="jv-poc-summary">{{ t('analysis.pocExp.summary', summary) }}</p>
    <article v-for="finding in displayedFindings" :key="finding.url" class="jv-poc-finding">
      <div class="jv-poc-heading">
        <span class="jv-ref-icon"><Bomb :size="12" :stroke-width="2" /></span>
        <a :href="finding.url" target="_blank" rel="noopener noreferrer" class="jv-ref-link">
          {{ finding.title || finding.url }}
        </a>
        <el-tag :type="statusType(finding.status)" size="small">{{ statusLabel(finding.status) }}</el-tag>
      </div>
      <div class="jv-poc-url">
        <span class="jv-ref-source">{{ finding.source === 'TAVILY_POC' ? 'Tavily' : finding.source }}</span>
        <a :href="finding.url" target="_blank" rel="noopener noreferrer">{{ finding.url }}</a>
      </div>
      <p v-if="finding.searchExcerpt || finding.summary" class="jv-poc-excerpt">
        {{ (finding.searchExcerpt || finding.summary).slice(0, 320) }}
      </p>
      <p v-if="finding.errorMessage" class="jv-poc-error">{{ finding.errorMessage }}</p>
    </article>
  </section>
</template>

<style scoped>
.jv-poc-findings { margin-top: 20px; }
.jv-poc-summary { color: var(--ink-2); font-size: 12px; margin: 0 0 12px; }
.jv-poc-search-failure { padding: 14px; margin-bottom: 12px; border: 1px solid var(--tint-critical-border); background: var(--tint-critical-bg); color: var(--code-vuln-text); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.jv-poc-search-failure p { margin: 6px 0 0; }
.jv-poc-finding { padding: 14px; margin: 8px 0; border: 1px solid var(--hairline); background: var(--row-stripe); }
.jv-poc-heading { display: flex; align-items: center; gap: 10px; }
.jv-poc-heading > a { flex: 1; min-width: 0; overflow-wrap: anywhere; }
.jv-poc-heading > .el-tag { flex: none; }
.jv-poc-url { display: flex; align-items: baseline; gap: 10px; margin-top: 8px; font-size: 12px; }
.jv-poc-url > a { color: var(--ink-2); overflow-wrap: anywhere; }
.jv-poc-excerpt { color: var(--ink-2); font-size: 12px; line-height: 1.6; margin: 8px 0 0; overflow-wrap: anywhere; }
.jv-poc-error { color: var(--code-vuln-text); font-size: 12px; line-height: 1.6; margin: 8px 0 0; overflow-wrap: anywhere; }
@media (max-width: 600px) {
  .jv-poc-heading { flex-wrap: wrap; }
}
</style>
