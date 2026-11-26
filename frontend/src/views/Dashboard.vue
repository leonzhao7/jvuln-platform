<script setup lang="ts">
import { ref, onMounted, computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { api, type CveTask } from '../api'
import { useI18n } from '../i18n'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Trash2, ArrowUpRight, Hexagon, Search, Plus, ChevronLeft, ChevronRight } from 'lucide-vue-next'

const router = useRouter()
const { t } = useI18n()
const tasks = ref<CveTask[]>([])
const loading = ref(false)
const searchQuery = ref('')
const selectedSeverity = ref<string | null>(null)
const pageSize = 10
const currentPage = ref(1)
const pageInput = ref('1')

const load = async () => {
  loading.value = true
  try { tasks.value = await api.listTasks() }
  finally { loading.value = false }
}

onMounted(load)

const deleteTask = async (cveId: string) => {
  try {
    await ElMessageBox.confirm(
      t('dashboard.deleteConfirm', { name: cveId }),
      t('dashboard.confirmDelete'),
      { confirmButtonText: t('common.delete'), cancelButtonText: t('common.cancel'), type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await api.deleteTask(cveId)
    ElMessage.success(t('dashboard.deleteSuccess'))
    await load()
  } catch (e: any) {
    ElMessage.error(e.response?.data?.error ?? t('dashboard.deleteFailed'))
  }
}

const cvssClass = (score: number) => {
  if (score >= 9)   return 'jv-tag jv-tag-critical'
  if (score >= 7)   return 'jv-tag jv-tag-high'
  if (score >= 4)   return 'jv-tag jv-tag-medium'
  return 'jv-tag jv-tag-low'
}

const statusClass = (s: string) => ({
  COMPLETED: 'jv-tag jv-tag-completed',
  RUNNING:   'jv-tag jv-tag-running',
  FAILED:    'jv-tag jv-tag-failed',
  PENDING:   'jv-tag jv-tag-pending',
}[s] ?? 'jv-tag jv-tag-pending')

const SEV ={ critical: '#e91e63', high: '#ff9800', medium: '#ffd700', low: '#00d9a3', none: '#5d6678' }

const cvssColor = (score?: number | null) => {
  if (!score) return SEV.none
  if (score >= 9) return SEV.critical
  if (score >= 7) return SEV.high
  if (score >= 4) return SEV.medium
  return SEV.low
}

const formatDuration = (start: string | null, end: string | null, status?: string) => {
  if (!start) return '—'
  const endMs = status === 'RUNNING' ? Date.now() : (end ? new Date(end).getTime() : NaN)
  if (Number.isNaN(endMs)) return '—'
  const ms = endMs - new Date(start).getTime()
  if (ms < 0) return '—'
  const sec = Math.floor(ms / 1000)
  if (sec < 60) return `${sec}s`
  const min = Math.floor(sec / 60)
  const remSec = sec % 60
  if (min < 60) return `${min}m ${remSec}s`
  const hr = Math.floor(min / 60)
  const remMin = min % 60
  return `${hr}h ${remMin}m`
}

const getSeverity = (score?: number | null): string => {
  if (!score || score === 0) return 'none'
  if (score >= 9) return 'critical'
  if (score >= 7) return 'high'
  if (score >= 4) return 'medium'
  return 'low'
}

const severityCounts = computed(() => {
  const counts = { critical: 0, high: 0, medium: 0, low: 0, none: 0 }
  for (const task of tasks.value) {
    const sev = getSeverity(task.cvssScore)
    counts[sev as keyof typeof counts]++
  }
  return counts
})

const filteredTasks = computed(() => {
  let result = tasks.value

  // 搜索过滤
  if (searchQuery.value.trim()) {
    const query = searchQuery.value.toLowerCase()
    result = result.filter(task =>
      task.cveId.toLowerCase().includes(query) ||
      (task.description && task.description.toLowerCase().includes(query))
    )
  }

  // 严重级别过滤
  if (selectedSeverity.value) {
    result = result.filter(task => getSeverity(task.cvssScore) === selectedSeverity.value)
  }

  return [...result].sort((a, b) => b.cveId.localeCompare(a.cveId, undefined, { numeric: true }))
})

const highlightParts = (text: string): Array<{ text: string; highlighted: boolean }> => {
  const query = searchQuery.value.trim()
  if (!query) return [{ text, highlighted: false }]

  const escaped = query.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const matcher = new RegExp(escaped, 'gi')
  const parts: Array<{ text: string; highlighted: boolean }> = []
  let cursor = 0
  for (const match of text.matchAll(matcher)) {
    const start = match.index ?? cursor
    if (start > cursor) parts.push({ text: text.slice(cursor, start), highlighted: false })
    parts.push({ text: match[0], highlighted: true })
    cursor = start + match[0].length
  }
  if (cursor < text.length) parts.push({ text: text.slice(cursor), highlighted: false })
  return parts
}

const pageCount = computed(() => Math.max(1, Math.ceil(filteredTasks.value.length / pageSize)))
const pageTasks = computed(() => {
  const start = (currentPage.value - 1) * pageSize
  return filteredTasks.value.slice(start, start + pageSize)
})
const pageItems = computed<Array<number | 'ellipsis-start' | 'ellipsis-end'>>(() => {
  const total = pageCount.value
  if (total <= 7) return Array.from({ length: total }, (_, index) => index + 1)

  const items: Array<number | 'ellipsis-start' | 'ellipsis-end'> = [1]
  const start = Math.max(2, currentPage.value - 1)
  const end = Math.min(total - 1, currentPage.value + 1)
  if (start > 2) items.push('ellipsis-start')
  for (let page = start; page <= end; page++) items.push(page)
  if (end < total - 1) items.push('ellipsis-end')
  items.push(total)
  return items
})

watch([searchQuery, selectedSeverity], () => {
  currentPage.value = 1
})
watch(pageCount, (total) => {
  if (currentPage.value > total) currentPage.value = total
})
watch(currentPage, (page) => {
  pageInput.value = String(page)
})

const goToPage = (page: number) => {
  currentPage.value = Math.min(Math.max(Math.trunc(page), 1), pageCount.value)
}

const jumpToPage = () => {
  const requestedPage = Number(pageInput.value)
  if (!Number.isFinite(requestedPage)) {
    pageInput.value = String(currentPage.value)
    return
  }
  goToPage(requestedPage)
}

const pageRange = computed(() => {
  const total = filteredTasks.value.length
  if (total === 0) return { start: 0, end: 0 }
  return {
    start: (currentPage.value - 1) * pageSize + 1,
    end: Math.min(currentPage.value * pageSize, total),
  }
})
</script>

<template>
  <div>
    <!-- Toolbar -->
    <div class="jv-toolbar">
      <div class="jv-toolbar-search">
        <Search :size="16" :stroke-width="2" />
        <input
          v-model="searchQuery"
          type="text"
          :placeholder="t('dashboard.searchPlaceholder')"
          class="jv-toolbar-input"
        />
      </div>
      <div class="jv-toolbar-filters">
        <button
          :class="['jv-severity-filter', 'filter-critical', { active: selectedSeverity === 'critical' }]"
          @click="selectedSeverity = selectedSeverity === 'critical' ? null : 'critical'"
        >
          {{ t('severity.critical') }}
          <span class="jv-filter-count">{{ severityCounts.critical }}</span>
        </button>
        <button
          :class="['jv-severity-filter', 'filter-high', { active: selectedSeverity === 'high' }]"
          @click="selectedSeverity = selectedSeverity === 'high' ? null : 'high'"
        >
          {{ t('severity.high') }}
          <span class="jv-filter-count">{{ severityCounts.high }}</span>
        </button>
        <button
          :class="['jv-severity-filter', 'filter-medium', { active: selectedSeverity === 'medium' }]"
          @click="selectedSeverity = selectedSeverity === 'medium' ? null : 'medium'"
        >
          {{ t('severity.medium') }}
          <span class="jv-filter-count">{{ severityCounts.medium }}</span>
        </button>
        <button
          :class="['jv-severity-filter', 'filter-low', { active: selectedSeverity === 'low' }]"
          @click="selectedSeverity = selectedSeverity === 'low' ? null : 'low'"
        >
          {{ t('severity.low') }}
          <span class="jv-filter-count">{{ severityCounts.low }}</span>
        </button>
      </div>
      <button class="jv-bar-cta" @click="router.push('/analysis/new')">
        <Plus :size="15" :stroke-width="2.4" />
        {{ t('dashboard.newAnalysis') }}
      </button>
    </div>

    <!-- Ledger -->
    <div class="jv-panel" v-loading="loading">
      <div class="jv-ledger-head">
        <span>{{ t('dashboard.cveId') }}</span>
        <span>{{ t('common.status') }}</span>
        <span>{{ t('dashboard.cvss') }}</span>
        <span class="jv-ledger-hide">{{ t('dashboard.description') }}</span>
        <span class="jv-ledger-hide">{{ t('dashboard.startedAt') }}</span>
        <span class="jv-ledger-hide">{{ t('dashboard.duration') }}</span>
        <span />
      </div>

      <div
        v-for="(row, i) in pageTasks" :key="row.cveId"
        class="jv-ledger-row"
        :style="{ animationDelay: Math.min(i, 12) * 28 + 'ms' }"
        @click="router.push(`/analysis/${row.cveId}`)"
      >
        <span class="jv-ledger-cve">
          <template v-for="(part, partIndex) in highlightParts(row.cveId)" :key="partIndex">
            <mark v-if="part.highlighted" class="jv-search-highlight">{{ part.text }}</mark>
            <span v-else>{{ part.text }}</span>
          </template>
          <ArrowUpRight :size="13" :stroke-width="2.2" />
        </span>
        <span><span :class="statusClass(row.status)">{{ t(`status.${row.status}`) }}</span></span>
        <span class="jv-ledger-score">
          <template v-if="row.cvssScore">
            <span :class="cvssClass(row.cvssScore)">{{ row.cvssScore }}</span>
            <span class="jv-ledger-score-bar">
              <i :style="{ width: (row.cvssScore / 10) * 100 + '%', background: cvssColor(row.cvssScore) }" />
            </span>
          </template>
          <span v-else class="jv-ledger-mono">—</span>
        </span>
        <span class="jv-ledger-text jv-ledger-hide" :title="row.description ?? ''">
          <template v-if="row.description">
            <template v-for="(part, partIndex) in highlightParts(row.description)" :key="partIndex">
              <mark v-if="part.highlighted" class="jv-search-highlight">{{ part.text }}</mark>
              <span v-else>{{ part.text }}</span>
            </template>
          </template>
          <template v-else>—</template>
        </span>
        <span class="jv-ledger-mono jv-ledger-hide">
          {{ row.createdAt?.replace('T', ' ').slice(0, 19) ?? '—' }}
        </span>
        <span class="jv-ledger-mono jv-ledger-hide">
          {{ formatDuration(row.createdAt, row.updatedAt, row.status) }}
        </span>
        <span class="jv-ledger-actions">
          <button
            class="jv-icon-btn"
            :title="t('common.delete')"
            @click.stop="deleteTask(row.cveId)"
          >
            <Trash2 :size="14" :stroke-width="1.9" />
          </button>
        </span>
      </div>

      <div v-if="!loading && tasks.length === 0" class="jv-empty">
        <Hexagon :size="42" :stroke-width="1.1" />
        <div class="jv-empty-title">{{ t('dashboard.empty') }}</div>
        <div class="jv-empty-sub">NO PIPELINE RUNS ON RECORD</div>
        <el-button type="primary" @click="router.push('/analysis/new')">
          {{ t('dashboard.startFirst') }}
        </el-button>
      </div>

      <nav v-if="filteredTasks.length > 0" class="jv-pagination" :aria-label="t('dashboard.pagination')">
        <span class="jv-pagination-summary">
          {{ t('dashboard.pageSummary', { start: pageRange.start, end: pageRange.end, total: filteredTasks.length }) }}
        </span>
        <div class="jv-pagination-controls">
          <button
            class="jv-page-arrow"
            type="button"
            :aria-label="t('dashboard.previousPage')"
            :title="t('dashboard.previousPage')"
            :disabled="currentPage <= 1"
            @click="goToPage(currentPage - 1)"
          >
            <ChevronLeft :size="16" :stroke-width="2" />
          </button>
          <template v-for="item in pageItems" :key="item">
            <span v-if="typeof item === 'string'" class="jv-page-ellipsis" aria-hidden="true">...</span>
            <button
              v-else
              class="jv-page-number"
              :class="{ active: item === currentPage }"
              type="button"
              :aria-label="t('dashboard.pageNumber', { page: item })"
              :aria-current="item === currentPage ? 'page' : undefined"
              @click="goToPage(item)"
            >
              {{ item }}
            </button>
          </template>
          <button
            class="jv-page-arrow"
            type="button"
            :aria-label="t('dashboard.nextPage')"
            :title="t('dashboard.nextPage')"
            :disabled="currentPage >= pageCount"
            @click="goToPage(currentPage + 1)"
          >
            <ChevronRight :size="16" :stroke-width="2" />
          </button>
          <label class="jv-page-jump">
            <span>{{ t('dashboard.goToPage') }}</span>
            <input
              v-model="pageInput"
              type="number"
              min="1"
              :max="pageCount"
              :aria-label="t('dashboard.goToPage')"
              @keydown.enter.prevent="jumpToPage"
              @blur="jumpToPage"
            />
            <span>/ {{ pageCount }}</span>
          </label>
        </div>
      </nav>
    </div>
  </div>
</template>
