<script lang="ts" setup>
import { adminListsStore } from '@/stores'
import type { TableInstance } from 'element-plus'
import { useHttp } from '@/http/http'
import type { BlogDelSys, PageAdapter } from '@/type/entity'
import { ButtonAuth } from '@/type/entity'
import { displayState } from '@/utils/position'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import { useI18n } from 'vue-i18n'
import { useUniversalData } from '@/composables'

const { t } = useI18n()
const { GET, POST } = useHttp()

const list = adminListsStore().lists.deleted
const tableRef = useTemplateRef<TableInstance>('tableRef')
const { fix, compact } = displayState(tableRef)
const restoring = ref(false)
const content = ref<BlogDelSys[]>([])
const totalElements = ref(0)
const { pageSize, pageNumber } = toRefs(list)

const fetchDeletedBlogs = async () => {
  const url = buildQueryUrl(API_ENDPOINTS.BLOG_ADMIN.GET_DELETED_BLOGS, {
    currentPage: pageNumber.value,
    size: pageSize.value
  })
  return GET<PageAdapter<BlogDelSys>>(url)
}

const applyDeletedBlogs = (data: PageAdapter<BlogDelSys>) => {
  content.value = data.content
  totalElements.value = data.totalElements
}

const { loading, refresh } = useUniversalData(
  'admin:deleted-blogs',
  fetchDeletedBlogs,
  applyDeletedBlogs
)

const handleCurrentChange = async (pageNo: number) => {
  pageNumber.value = pageNo
  await refresh()
}

const handleSizeChange = async (val: number) => {
  pageSize.value = val
  pageNumber.value = 1
  await refresh()
}

const handleResume = async (row: BlogDelSys) => {
  if (restoring.value) return
  restoring.value = true
  try {
    await POST<null>(API_ENDPOINTS.BLOG_ADMIN.RECOVER_BLOG(row.recoveryId), {})
    ElNotification({
      title: t('common.operationSuccess'),
      message: t('common.restoreSuccess'),
      type: 'success'
    })
    await refresh()
  } finally {
    restoring.value = false
  }
}
</script>

<template>
  <el-table
    ref="tableRef"
    :data="content"
    :style="{ width: '100%' }"
    border
    stripe
    v-loading="loading || restoring"
  >
    <el-table-column :label="t('common.title')" align="center" prop="title" min-width="180" />
    <el-table-column :label="t('common.description')" align="center" min-width="200">
      <template #default="scope">
        <BlogTextPreview :text="scope.row.description" :max-length="20" />
      </template>
    </el-table-column>

    <el-table-column :label="t('common.content')" align="center" min-width="200">
      <template #default="scope">
        <BlogTextPreview :text="scope.row.content" :max-length="30" markdown />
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

    <el-table-column :label="t('admin.readStats')" align="center" min-width="180">
      <template #default="scope">
        <div>{{ t('blog.totalReadCount', { count: scope.row.readCount }) }}</div>
      </template>
    </el-table-column>

    <el-table-column :label="t('common.cover')" align="center">
      <template #default="scope">
        <el-avatar shape="square" size="default" :src="scope.row.link" />
      </template>
    </el-table-column>

    <el-table-column :label="t('common.status')" align="center">
      <template #default="scope">
        <StatusTag :status="scope.row.status" />
      </template>
    </el-table-column>

    <!-- @vue-generic {BlogDelSys} -->
    <el-table-column :fixed="fix" :label="t('common.operations')" min-width="120" align="center">
      <template #default="scope">
        <AuthButton
          :auth="ButtonAuth.SYS_DELETE_RESUME"
          size="small"
          @click="handleResume(scope.row)"
        />
      </template>
    </el-table-column>
  </el-table>

  <el-pagination
    v-if="!loading || totalElements > 0"
    :pager-count="compact ? 5 : 7"
    @size-change="handleSizeChange"
    @current-change="handleCurrentChange"
    layout="->, total, sizes, prev, pager, next, jumper"
    :page-sizes="[5, 10, 20, 50]"
    :current-page="pageNumber"
    :page-size="pageSize"
    :total="totalElements"
  />
</template>

<style scoped>
@import '@/assets/main.css';

.el-pagination {
  margin-top: 10px;
}
</style>
