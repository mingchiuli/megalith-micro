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
import { useLatestRequest, useUniversalData } from '@/composables'

const { t } = useI18n()
const { GET, POST, DOWNLOAD } = useHttp()

const tableRef = useTemplateRef<TableInstance>('tableRef')
const { fixSelection, fix } = displayState(tableRef)
const multipleSelection = ref<AuthoritySys[]>([])
const dialogVisible = ref(false)
const loading = ref(true)
const { runLatest } = useLatestRequest(loading)
const delBtlStatus = ref(true)
const uploadPercentage = ref(0)
const showPercentage = ref(false)

const content = ref<AuthoritySys[]>([])
const services = ref<RouteService[]>([])
const servicesById = computed(() => new Map(services.value.map((service) => [service.id, service])))

const formRules = computed<FormRules<AuthorityForm>>(() => ({
  code: [
    {
      required: true,
      message: t('validation.enter', { field: t('admin.permissionCode') }),
      trigger: 'blur'
    }
  ],
  remark: [
    {
      required: true,
      message: t('validation.enter', { field: t('admin.remark') }),
      trigger: 'blur'
    }
  ],
  status: [
    {
      required: true,
      message: t('validation.select', { field: t('common.status') }),
      trigger: 'blur'
    }
  ],
  type: [
    {
      required: true,
      message: t('validation.select', { field: t('common.type') }),
      trigger: 'blur'
    }
  ],
  protocol: [
    {
      required: true,
      message: t('validation.select', { field: t('admin.protocol') }),
      trigger: 'blur'
    }
  ],
  methodType: [
    {
      required: true,
      message: t('validation.select', { field: t('admin.methodType') }),
      trigger: 'blur'
    }
  ],
  routePattern: [
    {
      required: true,
      message: t('validation.enter', { field: t('admin.routePattern') }),
      trigger: 'blur'
    }
  ],
  serviceId: [
    {
      required: true,
      message: t('validation.select', { field: t('admin.service') }),
      trigger: 'blur'
    }
  ]
}))

const form = reactive<AuthorityForm>({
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

const delBatch = async () => {
  const args: number[] = []
  multipleSelection.value.forEach((item) => {
    args.push(item.id)
  })
  await POST<null>(API_ENDPOINTS.AUTHORITY_ADMIN.DELETE_AUTHORITIES, args)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.batchDeleteSuccess'),
    type: 'success'
  })
  multipleSelection.value = []
  await queryAuthorities()
}

const download = async () => {
  await downloadSQLData(
    DOWNLOAD,
    API_ENDPOINTS.AUTHORITY_ADMIN.DOWNLOAD_AUTHORITIES,
    'authorities',
    uploadPercentage,
    showPercentage
  )
}

const handleDelete = async (row: AuthoritySys) => {
  const id: number[] = []
  id.push(row.id)
  await POST<null>(API_ENDPOINTS.AUTHORITY_ADMIN.DELETE_AUTHORITIES, id)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.deleteSuccess'),
    type: 'success'
  })
  await queryAuthorities()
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

const handleSelectionChange = (val: AuthoritySys[]) => {
  multipleSelection.value = val
  delBtlStatus.value = val.length === 0
}

type AuthorityListing = { authorities: AuthoritySys[]; services: RouteService[] }
const fetchAuthorities = async (): Promise<AuthorityListing> => {
  const url = buildQueryUrl(API_ENDPOINTS.AUTHORITY_ADMIN.GET_AUTHORITIES, { bootstrap: true })
  const data = await GET<AuthorityListing | AuthoritySys[]>(url)
  if (!Array.isArray(data)) return data
  return {
    authorities: data,
    services: await GET<RouteService[]>(API_ENDPOINTS.SERVICE_ADMIN.LIST)
  }
}
const applyAuthorities = (data: AuthorityListing) => {
  content.value = data.authorities
  services.value = data.services
}

const queryAuthorities = async () => {
  // Mutating an authority does not change the service directory.
  await runLatest(
    () => GET<AuthoritySys[]>(API_ENDPOINTS.AUTHORITY_ADMIN.GET_AUTHORITIES),
    (rows) => {
      content.value = rows
    }
  )
}

const handleClose = () => {
  dialogVisible.value = false
  clearForm()
}

const submitForm = async (payload: AuthorityForm) => {
  await POST<null>(API_ENDPOINTS.AUTHORITY_ADMIN.SAVE_AUTHORITY, payload)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.editSuccess'),
    type: 'success'
  })
  clearForm()
  dialogVisible.value = false
  await queryAuthorities()
}

const clearForm = () => {
  form.id = undefined
  form.code = ''
  form.remark = ''
  form.status = 0
  form.type = 0
  form.protocol = ''
  form.methodType = ''
  form.serviceId = undefined
  form.routePattern = ''
}

useUniversalData('admin:authorities', fetchAuthorities, applyAuthorities, { loading })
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
      <el-popconfirm :title="t('common.batchDeleteConfirm')" @confirm="delBatch">
        <template #reference>
          <el-button
            :type="getButtonType(ButtonAuth.SYS_AUTHORITY_BATCH_DEL)"
            size="large"
            :disabled="delBtlStatus"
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
    @selection-change="handleSelectionChange"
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
          <el-popconfirm :title="t('common.deleteConfirm')" @confirm="handleDelete(scope.row)">
            <template #reference>
              <el-button size="small" :type="getButtonType(ButtonAuth.SYS_AUTHORITY_DELETE)">{{
                getButtonTitle(ButtonAuth.SYS_AUTHORITY_DELETE)
              }}</el-button>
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
