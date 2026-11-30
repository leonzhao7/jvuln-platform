<script setup lang="ts">
import { Cable } from 'lucide-vue-next'
import { useI18n } from '../i18n'

defineProps<{ title: string; proxyAvailable: boolean }>()
const connection = defineModel<{
  useProxy: boolean
  connectTimeout: number
  readTimeout: number
  maxRetries: number
}>({ required: true })
const { t } = useI18n()
</script>

<template>
  <el-card class="jv-settings-card jv-connection-card">
    <template #header>
      <div class="jv-card-head">
        <span class="jv-panel-head-icon"><Cable :size="14" :stroke-width="2" /></span>
        <span class="jv-panel-head-title">{{ title }}</span>
      </div>
    </template>

    <el-form :model="connection" label-position="left" class="jv-connection-row" @submit.prevent>
      <el-form-item :label="t('proxy.useProxy')">
        <el-switch :model-value="proxyAvailable && connection.useProxy" :disabled="!proxyAvailable"
          @update:model-value="connection.useProxy = $event === true" />
      </el-form-item>
      <el-form-item :label="t('proxy.connectTimeout')">
        <el-input-number v-model="connection.connectTimeout" :min="1" :max="2147483647" :precision="0" />
      </el-form-item>
      <el-form-item :label="t('proxy.readTimeout')">
        <el-input-number v-model="connection.readTimeout" :min="1" :max="2147483647" :precision="0" />
      </el-form-item>
      <el-form-item :label="t('proxy.maxRetries')" class="jv-connection-retries">
        <el-input-number v-model="connection.maxRetries" :min="0" :max="10" :precision="0" />
      </el-form-item>
    </el-form>
  </el-card>
</template>
