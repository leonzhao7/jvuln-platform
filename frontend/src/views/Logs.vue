<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { isAxiosError } from 'axios'
import en from 'element-plus/es/locale/lang/en'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { RefreshCw } from 'lucide-vue-next'
import { api, type LlmLogDetail, type LlmLogSummary } from '../api'
import { useI18n } from '../i18n'

const { t, locale } = useI18n()
const pageSize = 10
const page = ref(1)
const total = ref(0)
const rows = ref<LlmLogSummary[]>([])
const listLoading = ref(false)
const listError = ref('')
const detailOpen = ref(false)
const detailId = ref<number>()
const detail = ref<LlmLogDetail>()
const detailLoading = ref(false)
const detailError = ref('')
let listRequest: AbortController | undefined
let detailRequest: AbortController | undefined

const dateFormat = computed(() => new Intl.DateTimeFormat(locale.value, {
  dateStyle: 'medium',
  timeStyle: 'medium',
}))
const numberFormat = computed(() => new Intl.NumberFormat(locale.value))
const outcomeType = { COMPLETED: 'success', FAILED: 'danger', CANCELLED: 'info' } as const

function formatTokens(count: number | null | undefined) {
  return count == null ? '—' : numberFormat.value.format(count)
}

function errorKey(error: unknown, fallback: string) {
  return isAxiosError(error) && [401, 403].includes(error.response?.status ?? 0)
    ? 'logs.forbidden'
    : fallback
}

async function load() {
  listRequest?.abort()
  const request = listRequest = new AbortController()
  listLoading.value = true
  listError.value = ''
  try {
    const result = await api.listLlmLogs(page.value, pageSize, request.signal)
    if (request.signal.aborted) return
    rows.value = result.items
    total.value = result.total
  } catch (error) {
    if (request.signal.aborted) return
    rows.value = []
    total.value = 0
    listError.value = errorKey(error, 'logs.loadFailed')
  } finally {
    if (!request.signal.aborted) listLoading.value = false
  }
}

async function openDetail(id: number) {
  detailRequest?.abort()
  const request = detailRequest = new AbortController()
  detailId.value = id
  detail.value = undefined
  detailError.value = ''
  detailLoading.value = true
  detailOpen.value = true
  try {
    const entry = await api.getLlmLog(id, request.signal)
    if (!request.signal.aborted) detail.value = entry
  } catch (error) {
    if (!request.signal.aborted) detailError.value = errorKey(error, 'logs.detailFailed')
  } finally {
    if (!request.signal.aborted) detailLoading.value = false
  }
}

watch(page, load, { immediate: true })
watch(detailOpen, visible => {
  if (!visible) {
    detailRequest?.abort()
    detail.value = undefined
  }
})
onBeforeUnmount(() => {
  listRequest?.abort()
  detailRequest?.abort()
})
</script>

<template>
  <section class="llm-logs">
    <header class="jv-page-header">
      <div>
        <h1>{{ t('logs.title') }}</h1>
        <p class="logs-subtitle">{{ t('logs.subtitle') }}</p>
      </div>
      <el-button :loading="listLoading" @click="load">
        <RefreshCw v-if="!listLoading" class="logs-refresh-icon" :size="14" aria-hidden="true" />
        <span>{{ t('logs.refresh') }}</span>
      </el-button>
    </header>

    <el-alert v-if="listError" type="error" :title="t(listError)" show-icon :closable="false" />
    <div v-else class="jv-panel">
      <el-table
        v-loading="listLoading"
        :data="rows"
        :empty-text="listLoading ? ' ' : t('logs.empty')"
        row-key="id"
        style="width: 100%"
      >
        <el-table-column :label="t('logs.startedAt')" min-width="190">
          <template #default="{ row }">
            <time :datetime="row.startedAt">{{ dateFormat.format(new Date(row.startedAt)) }}</time>
          </template>
        </el-table-column>
        <el-table-column :label="t('logs.cveId')" min-width="150" show-overflow-tooltip>
          <template #default="{ row }"><code>{{ row.cveId ?? '—' }}</code></template>
        </el-table-column>
        <el-table-column prop="model" :label="t('logs.model')" min-width="150" show-overflow-tooltip />
        <el-table-column :label="t('logs.endpoint')" min-width="185" show-overflow-tooltip>
          <template #default="{ row }"><code>{{ row.endpoint }}</code></template>
        </el-table-column>
        <el-table-column :label="t('logs.tokens')" min-width="235" align="right" show-overflow-tooltip>
          <template #default="{ row }: { row: LlmLogSummary }">
            <span class="logs-tokens">{{ formatTokens(row.requestTokens) }} / {{ formatTokens(row.cachedTokens) }} / {{ formatTokens(row.responseTokens) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('logs.httpStatus')" min-width="110">
          <template #default="{ row }">{{ row.httpStatus ?? '—' }}</template>
        </el-table-column>
        <el-table-column :label="t('logs.outcome')" min-width="115">
          <template #default="{ row }: { row: LlmLogSummary }">
            <el-tag :type="outcomeType[row.outcome]" size="small" :title="row.errorType ?? undefined">
              {{ t(`logs.${row.outcome}`) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="t('logs.duration')" min-width="105">
          <template #default="{ row }">{{ numberFormat.format(row.durationMs) }} ms</template>
        </el-table-column>
        <el-table-column width="92" align="right">
          <template #default="{ row }">
            <el-button link type="primary" :aria-label="t('logs.detail', { id: row.id })" @click="openDetail(row.id)">
              {{ t('common.view') }}
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <footer v-if="total" class="logs-pages">
        <span>{{ t('logs.total', { total: numberFormat.format(total) }) }}</span>
        <el-config-provider :locale="locale === 'zh-CN' ? zhCn : en">
          <el-pagination
            v-model:current-page="page"
            layout="prev, pager, next, jumper"
            :total="total"
            :page-size="pageSize"
          />
        </el-config-provider>
      </footer>
    </div>

    <el-dialog v-model="detailOpen" :title="t('logs.detail', { id: detailId ?? '' })" width="min(920px, 95vw)" align-center>
      <div v-loading="detailLoading" class="logs-detail">
        <el-alert v-if="detailError" type="error" :title="t(detailError)" show-icon :closable="false" />
        <div v-else-if="detail" class="logs-bodies">
          <section>
            <h3>{{ t('logs.request') }}</h3>
            <pre tabindex="0" :aria-label="t('logs.request')">{{ detail.requestBody }}</pre>
          </section>
          <section>
            <h3>{{ t('logs.response') }}</h3>
            <el-alert v-if="detail.responseTruncated" type="warning" :title="t('logs.truncated')" :closable="false" />
            <pre v-if="detail.responseBody" tabindex="0" :aria-label="t('logs.response')">{{ detail.responseBody }}</pre>
            <p v-else class="logs-subtitle">{{ t(detail.responseBody === null ? 'logs.noResponse' : 'logs.emptyResponse') }}</p>
          </section>
        </div>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.logs-subtitle { color: var(--ink-3); margin: 9px 0 0; }
.logs-refresh-icon { margin-right: 6px; }
.logs-tokens { font-variant-numeric: tabular-nums; }
.logs-pages {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 16px;
  padding: 12px 16px;
  color: var(--ink-3);
}
.logs-pages :deep(.el-pagination) { flex-wrap: wrap; }
.logs-detail { min-height: 56px; }
.logs-bodies { display: grid; gap: 20px; }
.logs-bodies h3 { margin-bottom: 8px; }
.logs-bodies pre {
  margin: 0;
  padding: 12px;
  max-height: 29vh;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  border: 1px solid var(--hairline);
  border-radius: var(--r-sm);
  background: var(--stratum-1);
  color: var(--ink-0);
  font-size: 12px;
  user-select: text;
}
.logs-bodies .el-alert { margin-bottom: 8px; }
</style>
