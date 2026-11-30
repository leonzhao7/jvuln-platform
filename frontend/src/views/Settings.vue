<script setup lang="ts">
import { computed, ref, onMounted } from 'vue'
import {
  api, type LlmConfig, type JavaProfile, type ProxySettings,
  type PocExpCredentialStatus,
} from '../api'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useI18n } from '../i18n'
import ConnectionSettingsPanel from '../components/ConnectionSettingsPanel.vue'
import {
  BrainCircuit, Coffee, KeyRound, Network, Plus, Plug, Pencil, Trash2,
  CheckCircle2, XCircle, SlidersHorizontal,
} from 'lucide-vue-next'

const { t } = useI18n()
const configs = ref<LlmConfig[]>([])
const loading = ref(false)
const dialogVisible = ref(false)
const dialogMode = ref<'add' | 'edit'>('add')
const editingId = ref<number | null>(null)
const testingId = ref<number | null>(null)
const activatingId = ref<number | null>(null)
const testResults = ref<Record<number, { ok: boolean; model?: string; response?: string; tokens?: string; error?: string }>>({})

const emptyForm = (): Omit<LlmConfig, 'id' | 'active'> => ({
  name: '',
  baseUrl: '',
  apiKey: '',
  model: '',
  endpoint: '/v1/chat/completions',
  userAgent: '',
})

const form = ref(emptyForm())
const saving = ref(false)

const loadConfigs = async () => {
  loading.value = true
  try {
    configs.value = await api.listLlmConfigs()
  } catch {
    ElMessage.error(t('settings.loadFailed'))
  } finally {
    loading.value = false
  }
}

const openAdd = () => {
  dialogMode.value = 'add'
  editingId.value = null
  form.value = emptyForm()
  dialogVisible.value = true
}

const openEdit = (cfg: LlmConfig) => {
  dialogMode.value = 'edit'
  editingId.value = cfg.id!
  form.value = {
    name: cfg.name ?? '',
    baseUrl: cfg.baseUrl ?? '',
    apiKey: cfg.apiKey ?? '',
    model: cfg.model ?? '',
    endpoint: cfg.endpoint ?? '/v1/chat/completions',
    userAgent: cfg.userAgent ?? '',
  }
  dialogVisible.value = true
}

const saveForm = async () => {
  if (!form.value.baseUrl || !form.value.model || !form.value.endpoint) {
    ElMessage.error(t('settings.baseUrlModelEndpointRequired'))
    return
  }
  saving.value = true
  try {
    if (dialogMode.value === 'add') {
      await api.createLlmConfig(form.value)
      ElMessage.success(t('settings.addSuccess'))
    } else {
      await api.updateLlmConfig(editingId.value!, form.value)
      ElMessage.success(t('settings.updateSuccess'))
    }
    dialogVisible.value = false
    await loadConfigs()
  } catch (e: any) {
    ElMessage.error(e.response?.data?.error ?? t('settings.saveFailed'))
  } finally {
    saving.value = false
  }
}

const activate = async (cfg: LlmConfig) => {
  activatingId.value = cfg.id!
  try {
    await api.activateLlmConfig(cfg.id!)
    ElMessage.success(t('settings.activateSuccess', { name: cfg.name || cfg.model }))
    await loadConfigs()
  } catch {
    ElMessage.error(t('settings.activateFailed'))
  } finally {
    activatingId.value = null
  }
}

const testConfig = async (cfg: LlmConfig) => {
  testingId.value = cfg.id!
  delete testResults.value[cfg.id!]
  try {
    const result = await api.testLlmConfig(cfg.id!)
    testResults.value = { ...testResults.value, [cfg.id!]: result }
  } catch (e: any) {
    testResults.value = { ...testResults.value, [cfg.id!]: { ok: false, error: e.response?.data?.error ?? e.message } }
  } finally {
    testingId.value = null
  }
}

const deleteConfig = async (cfg: LlmConfig) => {
  try {
    await ElMessageBox.confirm(
      t('settings.deleteConfirm', { name: cfg.name || cfg.model }),
      t('settings.confirmDelete'),
      { confirmButtonText: t('common.delete'), cancelButtonText: t('common.cancel'), type: 'warning' }
    )
    await api.deleteLlmConfig(cfg.id!)
    ElMessage.success(t('settings.deleteSuccess'))
    await loadConfigs()
  } catch (e: any) {
    if (e !== 'cancel') ElMessage.error(t('settings.deleteFailed'))
  }
}

/* ── Java Profiles ── */
const javaProfiles = ref<JavaProfile[]>([])
const jpLoading = ref(false)
const jpDialogVisible = ref(false)
const jpDialogMode = ref<'add' | 'edit'>('add')
const jpEditingId = ref<number | null>(null)
const jpSaving = ref(false)

const javaVersionOptions = ['8', '11', '17', '21']

const emptyJpForm = (): Omit<JavaProfile, 'id' | 'isDefault'> => ({
  name: '',
  javaVersion: '8',
  javaHome: '',
  springBootVersion: '',
  mavenJavaVersion: '',
  syntaxConstraints: '',
})

const jpForm = ref(emptyJpForm())

const mavenVersionMap: Record<string, string> = { '8': '1.8', '11': '11', '17': '17', '21': '21' }

const onJavaVersionChange = (v: string) => {
  jpForm.value.mavenJavaVersion = mavenVersionMap[v] ?? v
}

const loadJavaProfiles = async () => {
  jpLoading.value = true
  try {
    javaProfiles.value = await api.listJavaProfiles()
  } catch {
    ElMessage.error(t('javaProfiles.loadFailed'))
  } finally {
    jpLoading.value = false
  }
}

const openJpAdd = () => {
  jpDialogMode.value = 'add'
  jpEditingId.value = null
  jpForm.value = emptyJpForm()
  jpDialogVisible.value = true
}

const openJpEdit = (p: JavaProfile) => {
  jpDialogMode.value = 'edit'
  jpEditingId.value = p.id!
  jpForm.value = {
    name: p.name,
    javaVersion: p.javaVersion,
    javaHome: p.javaHome,
    springBootVersion: p.springBootVersion,
    mavenJavaVersion: p.mavenJavaVersion,
    syntaxConstraints: p.syntaxConstraints ?? '',
  }
  jpDialogVisible.value = true
}

const saveJpForm = async () => {
  if (!jpForm.value.name) {
    ElMessage.error(t('javaProfiles.nameRequired'))
    return
  }
  if (!jpForm.value.javaHome) {
    ElMessage.error(t('javaProfiles.javaHomeRequired'))
    return
  }
  jpSaving.value = true
  try {
    if (jpDialogMode.value === 'add') {
      await api.createJavaProfile(jpForm.value)
      ElMessage.success(t('javaProfiles.addSuccess'))
    } else {
      await api.updateJavaProfile(jpEditingId.value!, jpForm.value)
      ElMessage.success(t('javaProfiles.updateSuccess'))
    }
    jpDialogVisible.value = false
    await loadJavaProfiles()
  } catch (e: any) {
    ElMessage.error(e.response?.data?.error ?? t('javaProfiles.saveFailed'))
  } finally {
    jpSaving.value = false
  }
}

const deleteProfile = async (p: JavaProfile) => {
  try {
    await ElMessageBox.confirm(
      t('javaProfiles.deleteConfirm', { name: p.name }),
      t('javaProfiles.confirmDelete'),
      { confirmButtonText: t('common.delete'), cancelButtonText: t('common.cancel'), type: 'warning' }
    )
    await api.deleteJavaProfile(p.id!)
    ElMessage.success(t('javaProfiles.deleteSuccess'))
    await loadJavaProfiles()
  } catch (e: any) {
    if (e !== 'cancel') ElMessage.error(t('javaProfiles.deleteFailed'))
  }
}

/* ── PoC/EXP Credentials ── */
const credentialStatus = ref<PocExpCredentialStatus>({
  tavilyConfigured: false,
  tavilySource: 'missing',
  mineruConfigured: false,
  mineruSource: 'missing',
})
const credentialForm = ref({ tavilyApiKey: '', mineruApiToken: '' })
const clearCredential = ref({ tavily: false, mineru: false })
const credentialLoading = ref(false)
const credentialSaving = ref(false)

const loadPocExpCredentials = async () => {
  credentialLoading.value = true
  try {
    credentialStatus.value = await api.getPocExpCredentials()
  } catch {
    ElMessage.error(t('pocExpCredentials.loadFailed'))
  } finally {
    credentialLoading.value = false
  }
}

const credentialSourceLabel = (source: PocExpCredentialStatus['tavilySource']) =>
  t(`pocExpCredentials.source.${source}`)

const savePocExpCredentials = async () => {
  credentialSaving.value = true
  try {
    credentialStatus.value = await api.updatePocExpCredentials({
      ...credentialForm.value,
      clearTavily: clearCredential.value.tavily,
      clearMineru: clearCredential.value.mineru,
    })
    credentialForm.value = { tavilyApiKey: '', mineruApiToken: '' }
    clearCredential.value = { tavily: false, mineru: false }
    ElMessage.success(t('pocExpCredentials.saveSuccess'))
  } catch (e: any) {
    ElMessage.error(e.response?.data?.error ?? t('pocExpCredentials.saveFailed'))
  } finally {
    credentialSaving.value = false
  }
}

/* ── Proxy & Timeouts ── */
const proxyTypes = ['SOCKS5', 'SOCKS4', 'HTTP'] as const
const proxyEndpoint = ref<Pick<ProxySettings, 'proxyType' | 'proxyHost' | 'proxyPort'>>({
  proxyType: 'NONE', proxyHost: '', proxyPort: null,
})
const httpConnection = ref({ useProxy: false, connectTimeout: 5000, readTimeout: 8000, maxRetries: 3 })
const llmConnection = ref({ ...httpConnection.value, readTimeout: 300000 })
const proxyAvailable = computed(() => proxyEndpoint.value.proxyType !== 'NONE')
const legacyLlmProxy = ref(false)
const proxyLoading = ref(false)
const proxyLoaded = ref(false)
const proxySaving = ref(false)
const proxyTesting = ref(false)
const proxyTestResult = ref<{ ok: boolean; message?: string; error?: string } | null>(null)

const setProxyForm = (settings: ProxySettings) => {
  const scope = settings.proxyScope?.trim().toLowerCase() || 'all'
  const scopes = scope === 'all' ? ['url', 'llm'] : scope.split(/[,\s]+/)
  const inherited = !settings.llmProxyType || settings.llmProxyType === 'INHERIT'
  const dedicatedType = proxyTypes.find(type => type === settings.llmProxyType)
  const sharedConfigured = settings.proxyType !== 'NONE'
  proxyEndpoint.value = !sharedConfigured && dedicatedType
    ? { proxyType: dedicatedType, proxyHost: settings.llmProxyHost, proxyPort: settings.llmProxyPort }
    : { proxyType: settings.proxyType, proxyHost: settings.proxyHost, proxyPort: settings.proxyPort }
  legacyLlmProxy.value = Boolean(dedicatedType && sharedConfigured
    && (dedicatedType !== settings.proxyType || settings.llmProxyHost !== settings.proxyHost
      || settings.llmProxyPort !== settings.proxyPort))
  httpConnection.value = {
    useProxy: sharedConfigured && scopes.includes('url'),
    connectTimeout: settings.urlConnectTimeout,
    readTimeout: settings.urlReadTimeout,
    maxRetries: settings.httpMaxRetries,
  }
  llmConnection.value = {
    useProxy: Boolean(dedicatedType) || (inherited && sharedConfigured && scopes.includes('llm')),
    connectTimeout: settings.llmConnectTimeout ?? settings.urlConnectTimeout,
    readTimeout: settings.llmTimeout,
    maxRetries: settings.llmMaxRetries ?? settings.httpMaxRetries,
  }
}

const proxyDraft = (): ProxySettings => {
  const http = httpConnection.value
  const llm = llmConnection.value
  const scopes: string[] = []
  if (proxyAvailable.value && http.useProxy) scopes.push('url')
  if (proxyAvailable.value && llm.useProxy) scopes.push('llm')
  return {
    ...proxyEndpoint.value,
    proxyScope: scopes.join(',') || 'none',
    llmProxyType: 'INHERIT',
    llmProxyHost: null,
    llmProxyPort: null,
    urlConnectTimeout: http.connectTimeout,
    urlReadTimeout: http.readTimeout,
    llmConnectTimeout: llm.connectTimeout,
    llmTimeout: llm.readTimeout,
    httpMaxRetries: http.maxRetries,
    llmMaxRetries: llm.maxRetries,
  }
}

const loadProxy = async () => {
  proxyLoading.value = true
  try {
    setProxyForm(await api.getProxySettings())
    proxyLoaded.value = true
  } catch {
    ElMessage.error(t('proxy.loadFailed'))
  } finally {
    proxyLoading.value = false
  }
}

const saveProxy = async () => {
  const valid = [httpConnection.value, llmConnection.value].every(connection =>
    Number.isInteger(connection.connectTimeout) && connection.connectTimeout > 0
    && Number.isInteger(connection.readTimeout) && connection.readTimeout > 0
    && Number.isInteger(connection.maxRetries) && connection.maxRetries >= 0 && connection.maxRetries <= 10)
  if (!valid) {
    ElMessage.error(t('proxy.invalidConnection'))
    return
  }
  proxySaving.value = true
  try {
    setProxyForm(await api.updateProxySettings(proxyDraft()))
    ElMessage.success(t('proxy.saveSuccess'))
  } catch (e: any) {
    ElMessage.error(e.response?.data?.error ?? t('proxy.saveFailed'))
  } finally {
    proxySaving.value = false
  }
}

const testProxy = async () => {
  proxyTesting.value = true
  proxyTestResult.value = null
  try {
    proxyTestResult.value = await api.testProxy(proxyEndpoint.value)
  } catch (e: any) {
    proxyTestResult.value = { ok: false, error: e.response?.data?.error ?? e.message }
  } finally {
    proxyTesting.value = false
  }
}

onMounted(() => {
  loadConfigs()
  loadJavaProfiles()
  loadProxy()
  loadPocExpCredentials()
})
</script>

<template>
  <div class="jv-settings">
    <div class="jv-settings-header">
      <div>
        <h2 class="jv-settings-title">{{ t('settings.title') }}</h2>
      </div>
      <div class="jv-panel-head-spacer" />
      <span class="jv-settings-chip">
        <SlidersHorizontal :size="11" :stroke-width="2.2" />
        {{ configs.length }} LLM / {{ javaProfiles.length }} JDK
      </span>
    </div>

    <!-- LLM Configurations -->
    <el-card>
      <template #header>
        <div class="jv-card-head">
          <span class="jv-panel-head-icon"><BrainCircuit :size="14" :stroke-width="2" /></span>
          <span class="jv-panel-head-title">{{ t('settings.llmConfigurations') }}</span>
          <div class="jv-panel-head-spacer" />
          <button class="jv-bar-cta" style="height: 32px; padding: 0 14px; font-size: 12px;" @click="openAdd">
            <Plus :size="13" :stroke-width="2.4" />
            {{ t('settings.addNew') }}
          </button>
        </div>
      </template>

      <el-table :data="configs" v-loading="loading" style="width:100%"
        :row-class-name="(row: any) => row.row.active ? 'active-row' : ''">

        <el-table-column label="" width="64" align="center">
          <template #default="{ row }">
            <el-radio
              :model-value="row.active"
              :value="true"
              :disabled="activatingId === row.id"
              @change="!row.active && activate(row)"
            ><span></span></el-radio>
          </template>
        </el-table-column>

        <el-table-column :label="t('settings.name')" min-width="140">
          <template #default="{ row }">
            <span>{{ row.name || t('settings.unnamed') }}</span>
          </template>
        </el-table-column>

        <el-table-column :label="t('settings.endpoint')" min-width="190">
          <template #default="{ row }">
            <span class="jv-cell-mono">{{ row.endpoint || '—' }}</span>
          </template>
        </el-table-column>

        <el-table-column :label="t('settings.model')" min-width="180">
          <template #default="{ row }">
            <span class="jv-cell-mono is-strong">{{ row.model || '—' }}</span>
          </template>
        </el-table-column>

        <el-table-column :label="t('settings.baseUrl')" min-width="200">
          <template #default="{ row }">
            <span class="jv-cell-mono is-dim">
              {{ row.baseUrl ? (row.baseUrl.length > 35 ? row.baseUrl.substring(0, 35) + '…' : row.baseUrl) : '—' }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="" width="200" align="right">
          <template #default="{ row }">
            <div class="jv-row-actions">
              <el-button size="small" :loading="testingId === row.id" @click="testConfig(row)">
                <Plug v-if="testingId !== row.id" :size="12" :stroke-width="2.2" style="margin-right:5px" />
                {{ t('common.test') }}
              </el-button>
              <el-button size="small" @click="openEdit(row)">
                <Pencil :size="12" :stroke-width="2.2" style="margin-right:5px" />
                {{ t('common.edit') }}
              </el-button>
              <el-button size="small" type="danger" plain @click="deleteConfig(row)">
                <Trash2 :size="12" :stroke-width="2.2" style="margin-right:5px" />
                {{ t('common.delete') }}
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <!-- Test results inline below table -->
      <div v-for="cfg in configs" :key="'tr-' + cfg.id">
        <div v-if="testResults[cfg.id!]" class="jv-test-result"
          :class="testResults[cfg.id!].ok ? 'jv-test-ok' : 'jv-test-fail'">
          <span class="jv-test-label">
            <CheckCircle2 v-if="testResults[cfg.id!].ok" :size="13" :stroke-width="2.2" />
            <XCircle v-else :size="13" :stroke-width="2.2" />
            {{ cfg.name || cfg.model }}:
            {{ testResults[cfg.id!].ok ? t('settings.connected') : t('settings.failed') }}
          </span>
          <span v-if="testResults[cfg.id!].ok" class="jv-test-detail">
            {{ testResults[cfg.id!].model }} · "{{ testResults[cfg.id!].response }}" · {{ testResults[cfg.id!].tokens }} tokens
          </span>
          <span v-else class="jv-test-detail is-error">{{ testResults[cfg.id!].error }}</span>
        </div>
      </div>

      <div v-if="configs.length === 0 && !loading" class="jv-settings-empty">
        {{ t('settings.empty') }}
      </div>
    </el-card>

    <!-- Add / Edit Dialog -->
    <el-dialog v-model="dialogVisible"
      :title="dialogMode === 'add' ? t('settings.addTitle') : t('settings.editTitle')"
      width="680px">

      <el-form :model="form" label-position="top">
        <el-form-item :label="t('settings.configName')">
          <el-input v-model="form.name" :placeholder="t('settings.configNamePlaceholder')" />
        </el-form-item>

        <el-form-item :label="t('settings.baseUrl')">
          <el-input v-model="form.baseUrl" placeholder="http://localhost:3000/v1" />
        </el-form-item>

        <el-form-item :label="t('settings.apiKey')">
          <el-input v-model="form.apiKey" type="password" show-password
            :placeholder="t('settings.apiKeyPlaceholder')" />
        </el-form-item>

        <div class="jv-field-grid is-2">
          <el-form-item :label="t('settings.model')">
            <el-input v-model="form.model" :placeholder="t('settings.modelPlaceholder')" />
          </el-form-item>
          <el-form-item :label="t('settings.endpoint')">
            <el-select v-model="form.endpoint" style="width:100%" :teleported="false">
              <el-option label="/v1/chat/completions" value="/v1/chat/completions" />
              <el-option label="/v1/responses" value="/v1/responses" />
              <el-option label="/v1/messages" value="/v1/messages" />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item :label="t('settings.userAgent')">
          <el-input v-model="form.userAgent" :placeholder="t('settings.userAgentPlaceholder')" />
        </el-form-item>

      </el-form>

      <template #footer>
        <div class="jv-dialog-actions">
          <button class="jv-btn-secondary" @click="dialogVisible = false">{{ t('common.cancel') }}</button>
          <button class="jv-bar-cta" :disabled="saving" @click="saveForm">{{ t('common.save') }}</button>
        </div>
      </template>
    </el-dialog>

    <!-- PoC/EXP service credentials -->
    <el-card class="jv-settings-card" v-loading="credentialLoading">
      <template #header>
        <div class="jv-card-head">
          <span class="jv-panel-head-icon"><KeyRound :size="14" :stroke-width="2" /></span>
          <span class="jv-panel-head-title">{{ t('pocExpCredentials.title') }}</span>
        </div>
      </template>

      <p class="jv-credential-description">{{ t('pocExpCredentials.description') }}</p>
      <el-form :model="credentialForm" label-position="top" class="jv-proxy-form"
        :disabled="credentialLoading || credentialSaving">
        <div class="jv-field-grid is-2">
          <el-form-item>
            <template #label>
              <div class="jv-credential-label">
                <span>{{ t('pocExpCredentials.tavilyApiKey') }}</span>
                <el-tag :type="credentialStatus.tavilyConfigured ? 'success' : 'info'" size="small">
                  {{ credentialSourceLabel(credentialStatus.tavilySource) }}
                </el-tag>
              </div>
            </template>
            <el-input v-model="credentialForm.tavilyApiKey" type="password" show-password
              autocomplete="new-password"
              :aria-label="t('pocExpCredentials.tavilyApiKey')"
              :disabled="clearCredential.tavily"
              :placeholder="credentialStatus.tavilyConfigured
                ? t('pocExpCredentials.keepExisting') : t('pocExpCredentials.tavilyPlaceholder')" />
            <el-checkbox v-model="clearCredential.tavily" class="jv-credential-clear"
              :disabled="credentialStatus.tavilySource !== 'database'">
              {{ t('pocExpCredentials.clearSaved') }}
            </el-checkbox>
          </el-form-item>

          <el-form-item>
            <template #label>
              <div class="jv-credential-label">
                <span>{{ t('pocExpCredentials.mineruApiToken') }}</span>
                <el-tag :type="credentialStatus.mineruConfigured ? 'success' : 'info'" size="small">
                  {{ credentialSourceLabel(credentialStatus.mineruSource) }}
                </el-tag>
              </div>
            </template>
            <el-input v-model="credentialForm.mineruApiToken" type="password" show-password
              autocomplete="new-password"
              :aria-label="t('pocExpCredentials.mineruApiToken')"
              :disabled="clearCredential.mineru"
              :placeholder="credentialStatus.mineruConfigured
                ? t('pocExpCredentials.keepExisting') : t('pocExpCredentials.mineruPlaceholder')" />
            <el-checkbox v-model="clearCredential.mineru" class="jv-credential-clear"
              :disabled="credentialStatus.mineruSource !== 'database'">
              {{ t('pocExpCredentials.clearSaved') }}
            </el-checkbox>
          </el-form-item>
        </div>

        <p class="jv-credential-description">{{ t('pocExpCredentials.fallbackHint') }}</p>

        <div class="jv-proxy-actions">
          <el-button type="primary" :loading="credentialSaving" @click="savePocExpCredentials">
            {{ t('common.save') }}
          </el-button>
        </div>
      </el-form>
    </el-card>

    <!-- Java Profiles -->
    <el-card class="jv-settings-card">
      <template #header>
        <div class="jv-card-head">
          <span class="jv-panel-head-icon"><Coffee :size="14" :stroke-width="2" /></span>
          <span class="jv-panel-head-title">{{ t('javaProfiles.title') }}</span>
          <div class="jv-panel-head-spacer" />
          <button class="jv-bar-cta" style="height: 32px; padding: 0 14px; font-size: 12px;" @click="openJpAdd">
            <Plus :size="13" :stroke-width="2.4" />
            {{ t('javaProfiles.addNew') }}
          </button>
        </div>
      </template>

      <el-table :data="javaProfiles" v-loading="jpLoading" style="width:100%"
        :row-class-name="(row: any) => row.row.isDefault ? 'active-row' : ''">

        <el-table-column :label="t('javaProfiles.name')" min-width="120">
          <template #default="{ row }">
            <div class="jv-cell-flex">
              <span>{{ row.name }}</span>
              <span v-if="row.isDefault" class="jv-tag jv-tag-completed">{{ t('javaProfiles.isDefault') }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column :label="t('javaProfiles.javaVersion')" width="110">
          <template #default="{ row }">
            <span class="jv-tag jv-tag-pending">Java {{ row.javaVersion }}</span>
          </template>
        </el-table-column>

        <el-table-column :label="t('javaProfiles.javaHome')" min-width="220">
          <template #default="{ row }">
            <span class="jv-cell-mono is-dim">
              {{ row.javaHome ? (row.javaHome.length > 40 ? row.javaHome.substring(0, 40) + '…' : row.javaHome) : '—' }}
            </span>
          </template>
        </el-table-column>

        <el-table-column label="" width="160" align="right">
          <template #default="{ row }">
            <div class="jv-row-actions">
              <el-button size="small" @click="openJpEdit(row)">
                <Pencil :size="12" :stroke-width="2.2" style="margin-right:5px" />
                {{ t('common.edit') }}
              </el-button>
              <el-button size="small" type="danger" plain @click="deleteProfile(row)">
                <Trash2 :size="12" :stroke-width="2.2" style="margin-right:5px" />
                {{ t('common.delete') }}
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="javaProfiles.length === 0 && !jpLoading" class="jv-settings-empty">
        {{ t('javaProfiles.empty') }}
      </div>
    </el-card>

    <!-- Java Profile Add / Edit Dialog -->
    <el-dialog v-model="jpDialogVisible"
      :title="jpDialogMode === 'add' ? t('javaProfiles.addTitle') : t('javaProfiles.editTitle')"
      width="680px">

      <el-form :model="jpForm" label-position="top">
        <el-form-item :label="t('javaProfiles.name')">
          <el-input v-model="jpForm.name" placeholder="Java 17" />
        </el-form-item>

        <el-form-item :label="t('javaProfiles.javaVersion')">
          <el-select v-model="jpForm.javaVersion" @change="onJavaVersionChange" style="width:100%" :teleported="false">
            <el-option v-for="v in javaVersionOptions" :key="v" :label="'Java ' + v" :value="v" />
          </el-select>
        </el-form-item>

        <el-form-item :label="t('javaProfiles.javaHome')">
          <el-input v-model="jpForm.javaHome" :placeholder="t('javaProfiles.javaHomePlaceholder')" />
        </el-form-item>
      </el-form>

      <template #footer>
        <div class="jv-dialog-actions">
          <el-button @click="jpDialogVisible = false">{{ t('common.cancel') }}</el-button>
          <el-button type="primary" :loading="jpSaving" @click="saveJpForm">{{ t('common.save') }}</el-button>
        </div>
      </template>
    </el-dialog>

    <section :aria-label="t('proxy.sectionTitle')" v-loading="proxyLoading || proxySaving">
      <el-card class="jv-settings-card jv-connection-card">
        <template #header>
          <div class="jv-card-head">
            <span class="jv-panel-head-icon"><Network :size="14" :stroke-width="2" /></span>
            <span class="jv-panel-head-title">{{ t('proxy.title') }}</span>
          </div>
        </template>

        <el-form :model="proxyEndpoint" label-position="left" class="jv-connection-row" @submit.prevent>
          <el-form-item :label="t('proxy.proxyType')">
            <el-select v-model="proxyEndpoint.proxyType" class="jv-connection-proxy-type">
              <el-option label="NONE" value="NONE" />
              <el-option v-for="type in proxyTypes" :key="type" :label="type" :value="type" />
            </el-select>
          </el-form-item>
          <el-form-item :label="t('proxy.proxyHost')">
            <el-input v-model="proxyEndpoint.proxyHost" class="jv-connection-proxy-host"
              :placeholder="t('proxy.proxyHostPlaceholder')" :disabled="!proxyAvailable" />
          </el-form-item>
          <el-form-item :label="t('proxy.proxyPort')">
            <el-input v-model.number="proxyEndpoint.proxyPort" class="jv-connection-proxy-port"
              type="number" :min="1" :max="65535" :placeholder="t('proxy.proxyPortPlaceholder')"
              :disabled="!proxyAvailable" />
          </el-form-item>
          <el-button :loading="proxyTesting" :disabled="!proxyAvailable" @click="testProxy">
            <Plug v-if="!proxyTesting" :size="13" :stroke-width="2.2" style="margin-right:6px" />
            {{ t('common.test') }}
          </el-button>
          <div v-if="proxyTestResult" role="status" class="jv-test-result"
            :class="proxyTestResult.ok ? 'jv-test-ok' : 'jv-test-fail'">
            <span class="jv-test-label">
              <CheckCircle2 v-if="proxyTestResult.ok" :size="13" :stroke-width="2.2" />
              <XCircle v-else :size="13" :stroke-width="2.2" />
              {{ proxyTestResult.ok ? t('proxy.testOk') : t('proxy.testFail') }}
            </span>
            <span v-if="proxyTestResult.message" class="jv-test-detail">{{ proxyTestResult.message }}</span>
            <span v-if="proxyTestResult.error" class="jv-test-detail is-error">{{ proxyTestResult.error }}</span>
          </div>
        </el-form>
      </el-card>

      <ConnectionSettingsPanel v-model="httpConnection" :title="t('proxy.httpConnection')"
        :proxy-available="proxyAvailable" />
      <ConnectionSettingsPanel v-model="llmConnection" :title="t('proxy.llmConnection')"
        :proxy-available="proxyAvailable" />

      <p v-if="legacyLlmProxy" class="jv-connection-note">{{ t('proxy.legacyLlmProxy') }}</p>
      <div class="jv-connection-actions">
        <el-button type="primary" :loading="proxySaving" :disabled="!proxyLoaded" @click="saveProxy">
          {{ t('proxy.save') }}
        </el-button>
      </div>
    </section>
  </div>
</template>
