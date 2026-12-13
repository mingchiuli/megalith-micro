<script lang="ts" setup>
import type { FormInstance, FormRules } from 'element-plus'
import { useI18n } from 'vue-i18n'
import { useUniversalData } from '@/composables'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { useHttp } from '@/http/http'
import { ButtonAuth, type RouteService } from '@/type/entity'
import { checkButtonAuth, getButtonTitle, getButtonType } from '@/utils/permissions'

const { GET, POST } = useHttp()
const { t } = useI18n()
const api = API_ENDPOINTS.SERVICE_ADMIN
const services = ref<RouteService[]>([])
const { refresh, loading } = useUniversalData(
  'admin:services',
  () => GET<RouteService[]>(api.LIST),
  (rows) => {
    services.value = rows
  }
)
const visible = ref(false)
const busy = ref(false)
const formRef = ref<FormInstance>()
const form = ref<Partial<RouteService>>({})
const rules = computed<FormRules<RouteService>>(() => ({
  name: [
    {
      required: true,
      whitespace: true,
      message: t('validation.enter', { field: t('admin.serviceName') })
    }
  ],
  host: [
    {
      required: true,
      whitespace: true,
      message: t('validation.enter', { field: t('admin.serviceHost') })
    }
  ],
  port: [
    {
      required: true,
      type: 'integer',
      min: 1,
      max: 65535,
      message: t('validation.enter', { field: t('admin.port') })
    }
  ]
}))

const edit = (service?: RouteService) => {
  form.value = { ...service }
  visible.value = true
}

const mutate = async (id?: number) => {
  if (busy.value) return
  busy.value = true
  try {
    if (id === undefined) {
      if (!(await formRef.value?.validate().catch(() => false))) return
      await POST<null>(api.SAVE, { ...form.value })
      visible.value = false
    } else {
      await POST<null>(api.DELETE(id), null)
    }
    ElNotification({ title: t('common.operationSuccess'), type: 'success' })
    await refresh()
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <AuthButton :auth="ButtonAuth.SYS_SERVICE_CREATE" size="large" :disabled="busy" @click="edit()" />
  <el-table v-loading="loading" :data="services" row-key="id" border stripe>
    <el-table-column :label="t('admin.serviceName')" prop="name" min-width="160" />
    <el-table-column :label="t('admin.serviceHost')" prop="host" min-width="240" />
    <el-table-column :label="t('admin.port')" prop="port" width="120" />
    <!-- @vue-generic {RouteService} -->
    <el-table-column :label="t('common.operations')" width="180" align="center">
      <template #default="{ row }">
        <AuthButton
          :auth="ButtonAuth.SYS_SERVICE_EDIT"
          size="small"
          :disabled="busy"
          @click="edit(row)"
        />
        <el-popconfirm
          v-if="checkButtonAuth(ButtonAuth.SYS_SERVICE_DELETE)"
          :title="t('common.deleteConfirm')"
          @confirm="mutate(row.id)"
        >
          <template #reference>
            <el-button
              :type="getButtonType(ButtonAuth.SYS_SERVICE_DELETE)"
              size="small"
              :disabled="busy"
            >
              {{ getButtonTitle(ButtonAuth.SYS_SERVICE_DELETE) }}
            </el-button>
          </template>
        </el-popconfirm>
      </template>
    </el-table-column>
  </el-table>
  <el-dialog
    v-model="visible"
    :title="t('common.addEdit')"
    width="min(540px, 95vw)"
    destroy-on-close
  >
    <el-alert :title="t('admin.serviceHint')" type="warning" :closable="false" show-icon />
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent>
      <el-form-item :label="t('admin.serviceName')" prop="name">
        <el-input v-model.trim="form.name" maxlength="100" />
      </el-form-item>
      <el-form-item :label="t('admin.serviceHost')" prop="host">
        <el-input v-model.trim="form.host" placeholder="example.svc.chiu.wiki" />
      </el-form-item>
      <el-form-item :label="t('admin.port')" prop="port">
        <el-input-number
          v-model="form.port"
          :min="1"
          :max="65535"
          :precision="0"
          :controls="false"
        />
      </el-form-item>
      <AuthButton :auth="ButtonAuth.SYS_SERVICE_SAVE" :loading="busy" @click="mutate()" />
    </el-form>
  </el-dialog>
</template>

<style scoped>
.el-table,
.el-form {
  margin-top: 18px;
}
</style>
