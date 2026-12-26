<script lang="ts" setup>
import { useHttp } from '@/http/http'
import type { AuthorityForm, AuthoritySys, RouteService } from '@/type/entity'
import type { FormRules, TableInstance } from 'element-plus'
import { ButtonAuth, AuthStatus } from '@/type/entity'
import { downloadSQLData } from '@/utils/download'
import { checkButtonAuth, getButtonType, getButtonTitle } from '@/utils/permissions'
import { displayState } from '@/utils/position'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import { useI18n } from 'vue-i18n'
import { useUniversalData } from '@/composables'
import { useTableDelete } from '@/composables/admin/useTableDelete'
import { useRequiredRules } from '@/composables/admin/useRequiredRules'

const { t } = useI18n()
const { GET, POST, DOWNLOAD } = useHttp()

const tableRef = useTemplateRef<TableInstance>('tableRef')
const { fixSelection, fix } = displayState(tableRef)
const dialogVisible = ref(false)
const uploadPercentage = ref(0)
const showPercentage = ref(false)

const content = ref<AuthoritySys[]>([])
const services = ref<RouteService[]>([])
const servicesById = computed(() => new Map(services.value.map((service) => [service.id, service])))

const { enter, select } = useRequiredRules()
const formRules = computed<FormRules<AuthorityForm>>(() => ({
  code: enter('admin.permissionCode'),
  remark: enter('admin.remark'),
  status: select('common.status'),
  type: select('common.type'),
  protocol: select('admin.protocol'),
  methodType: select('admin.methodType'),
  routePattern: enter('admin.routePattern'),
  serviceId: select('admin.service')
}))

const emptyForm = (): AuthorityForm => ({
  id: undefined,
  code: '',
  remark: '',
  status: 0,
  type: 0,
  protocol: '',
  methodType: '',
  routePattern: '',
  serviceId: undefined
})

const form = reactive(emptyForm())

const download = async () => {
  await downloadSQLData(
    DOWNLOAD,
    API_ENDPOINTS.AUTHORITY_ADMIN.DOWNLOAD_AUTHORITIES,
    'authorities',
    uploadPercentage,
    showPercentage
  )
}

const handleEdit = async (row: AuthoritySys) => {
  const data = await GET<AuthoritySys>(API_ENDPOINTS.AUTHORITY_ADMIN.GET_AUTHORITY_INFO(row.id))
  const { id, code, remark, protocol, methodType, routePattern, serviceId, type, status } = data
  Object.assign(form, {
    id,
    code,
    remark,
    protocol,
    methodType,
    routePattern,
    serviceId,
    type,
    status
  })
  dialogVisible.value = true
}

type AuthorityListing = { authorities: AuthoritySys[]; services?: RouteService[] }
const fetchAuthorities = async (): Promise<AuthorityListing> => {
  const url = buildQueryUrl(API_ENDPOINTS.AUTHORITY_ADMIN.GET_AUTHORITIES, { bootstrap: true })
  const data = await GET<AuthorityListing | AuthoritySys[]>(url)
  if (!Array.isArray(data)) return data
  return {
    authorities: data,
    services: await GET<RouteService[]>(API_ENDPOINTS.SERVICE_ADMIN.LIST)
  }
}
const { loading, refresh: queryAuthorities } = useUniversalData<AuthorityListing>(
  'admin:authorities',
  fetchAuthorities,
  (data) => {
    content.value = data.authorities
    if (data.services) services.value = data.services
  },
  {
    reload: async () => ({
      authorities: await GET<AuthoritySys[]>(API_ENDPOINTS.AUTHORITY_ADMIN.GET_AUTHORITIES)
    })
  }
)
const { selectedIds, selectRows, deleting, remove } = useTableDelete(
  API_ENDPOINTS.AUTHORITY_ADMIN.DELETE_AUTHORITIES,
  queryAuthorities
)

const handleClose = () => {
  dialogVisible.value = false
  Object.assign(form, emptyForm())
}

const submitForm = async (payload: AuthorityForm) => {
  await POST<null>(API_ENDPOINTS.AUTHORITY_ADMIN.SAVE_AUTHORITY, payload)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.editSuccess'),
    type: 'success'
  })
  handleClose()
  await queryAuthorities()
}
</script>

<template>
  <el-form :inline="true" @submit.prevent class="button-form">
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_AUTHORITY_CREATE)">
      <el-button
        :type="getButtonType(ButtonAuth.SYS_AUTHORITY_CREATE)"
        size="large"
        @click="dialogVisible = true"
        >{{ getButtonTitle(ButtonAuth.SYS_AUTHORITY_CREATE) }}</el-button
      >
    </el-form-item>
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_AUTHORITY_BATCH_DEL)">
      <el-popconfirm :title="t('common.batchDeleteConfirm')" @confirm="remove('selected')">
        <template #reference>
          <el-button
            :type="getButtonType(ButtonAuth.SYS_AUTHORITY_BATCH_DEL)"
            size="large"
            :disabled="deleting || !selectedIds.length"
            >{{ getButtonTitle(ButtonAuth.SYS_AUTHORITY_BATCH_DEL) }}</el-button
          >
        </template>
      </el-popconfirm>
    </el-form-item>
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_AUTHORITY_DOWNLOAD)">
      <el-button
        :type="getButtonType(ButtonAuth.SYS_AUTHORITY_DOWNLOAD)"
        size="large"
        @click="download"
        >{{ getButtonTitle(ButtonAuth.SYS_AUTHORITY_DOWNLOAD) }}</el-button
      >
    </el-form-item>
    <el-form-item>
      <el-progress v-if="showPercentage" type="circle" :width="40" :percentage="uploadPercentage" />
    </el-form-item>
  </el-form>

  <el-table
    ref="tableRef"
    :data="content"
    :style="{ width: '100%' }"
    border
    stripe
    @selection-change="selectRows"
    v-loading="loading"
  >
    <el-table-column type="selection" :fixed="fixSelection" />
    <el-table-column
      :label="t('admin.permissionCode')"
      align="center"
      prop="code"
      min-width="300"
    />

    <el-table-column :label="t('admin.protocol')" align="center" prop="protocol" min-width="130" />
    <el-table-column
      :label="t('admin.methodType')"
      align="center"
      prop="methodType"
      min-width="130"
    />
    <el-table-column
      :label="t('admin.routePattern')"
      align="center"
      prop="routePattern"
      min-width="300"
    />
    <!-- @vue-generic {AuthoritySys} -->
    <el-table-column :label="t('admin.service')" align="center" min-width="230">
      <template #default="{ row }">
        {{ servicesById.get(row.serviceId)?.name ?? `${t('common.unknown')} #${row.serviceId}` }}
      </template>
    </el-table-column>

    <el-table-column :label="t('admin.remark')" min-width="300" align="center" prop="remark" />

    <el-table-column :label="t('common.status')" align="center">
      <template #default="scope">
        <StatusTag :status="scope.row.status" type="user" />
      </template>
    </el-table-column>

    <el-table-column :label="t('common.type')" align="center">
      <template #default="scope">
        <el-tag size="small" v-if="scope.row.type === AuthStatus.WHITE_LIST" type="success">{{
          t('admin.whiteList')
        }}</el-tag>
        <el-tag size="small" v-else-if="scope.row.type === AuthStatus.NEED_AUTH" type="warning">{{
          t('admin.authRequired')
        }}</el-tag>
      </template>
    </el-table-column>

    <el-table-column :label="t('common.createdAt')" min-width="180" align="center">
      <template #default="scope">
        <TimeColumn :time="scope.row.created" />
      </template>
    </el-table-column>

    <el-table-column :label="t('common.updatedAt')" min-width="180" align="center">
      <template #default="scope">
        <TimeColumn :time="scope.row.updated" />
      </template>
    </el-table-column>

    <!-- @vue-generic {AuthoritySys} -->
    <el-table-column :fixed="fix" :label="t('common.operations')" min-width="180" align="center">
      <template #default="scope">
        <template v-if="checkButtonAuth(ButtonAuth.SYS_AUTHORITY_EDIT)">
          <el-button
            size="small"
            :type="getButtonType(ButtonAuth.SYS_AUTHORITY_EDIT)"
            @click="handleEdit(scope.row)"
            >{{ getButtonTitle(ButtonAuth.SYS_AUTHORITY_EDIT) }}</el-button
          >
        </template>

        <template v-if="checkButtonAuth(ButtonAuth.SYS_AUTHORITY_DELETE)">
          <el-popconfirm :title="t('common.deleteConfirm')" @confirm="remove(scope.row.id)">
            <template #reference>
              <el-button
                :disabled="deleting"
                size="small"
                :type="getButtonType(ButtonAuth.SYS_AUTHORITY_DELETE)"
                >{{ getButtonTitle(ButtonAuth.SYS_AUTHORITY_DELETE) }}</el-button
              >
            </template>
          </el-popconfirm>
        </template>
      </template>
    </el-table-column>
  </el-table>

  <AuthorityEditorDialog
    v-model:visible="dialogVisible"
    :form="form"
    :services="services"
    :rules="formRules"
    @close="handleClose"
    @save="submitForm"
  />
</template>

<style scoped>
@import '@/assets/main.css';
</style>
