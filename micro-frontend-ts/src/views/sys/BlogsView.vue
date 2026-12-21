<script lang="ts" setup>
import { adminListsStore } from '@/stores'
import type { TableInstance } from 'element-plus'
import { useHttp } from '@/http/http'
import { Status, type BlogSys, type BlogVersion, type PageAdapter, ButtonAuth } from '@/type/entity'
import { downloadSQLData } from '@/utils/download'
import { checkButtonAuth, getButtonType, getButtonTitle } from '@/utils/permissions'
import { displayState } from '@/utils/position'
import { API_ENDPOINTS, buildCommonUrls, buildQueryUrl } from '@/config/apiConfig'
import { useI18n } from 'vue-i18n'
import { useLatestRequest, useUniversalData } from '@/composables'
import BlogVersionPanel from '@/components/sys/BlogVersionPanel.vue'

const { t } = useI18n()
const { GET, POST, DOWNLOAD } = useHttp()
const router = useRouter()

const list = adminListsStore().lists.blogs
const tableRef = useTemplateRef<TableInstance>('tableRef')
const { fixSelection, fix, compact } = displayState(tableRef)
const input = ref(list.keywords)
const multipleSelection = ref<BlogSys[]>([])
const delBtlStatus = ref(true)
const loading = ref(true)
const { runLatest } = useLatestRequest(loading)
const uploadPercentage = ref(0)
const showPercentage = ref(false)
const dateTimeScope = ref([...list.dates])
const status = ref(list.status)
const versionPanelVisible = ref(false)
const versionBlogId = ref<number>()
const statusOptions = computed(() => [
  {
    value: 0,
    label: t('common.public')
  },
  {
    value: 1,
    label: t('common.hidden')
  },
  {
    value: 2,
    label: t('common.masked')
  },
  {
    value: 3,
    label: t('common.draft')
  }
])

const content = ref<BlogSys[]>([])
const totalElements = ref(0)
const { pageSize, pageNumber } = toRefs(list)

const delBatch = async () => {
  const args: number[] = []
  multipleSelection.value.forEach((item) => {
    args.push(item.id)
  })
  await POST<null>(API_ENDPOINTS.BLOG_ADMIN.DELETE_BLOGS, args)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.batchDeleteSuccess'),
    type: 'success'
  })
  multipleSelection.value = []
  await searchBlogs()
}

const handleDelete = async (row: BlogSys) => {
  const id: number[] = []
  id.push(row.id)
  await POST<null>(API_ENDPOINTS.BLOG_ADMIN.DELETE_BLOGS, id)
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('common.deleteSuccess'),
    type: 'success'
  })
  await searchBlogs()
}

const handleEdit = (row: BlogSys) => {
  router.push({
    name: 'system-edit',
    query: {
      id: row.id
    }
  })
}

const handlePassword = async (row: BlogSys) => {
  const token = await POST<string>(API_ENDPOINTS.BLOG_ADMIN.LOCK_BLOG(row.id), {})
  ElNotification({
    title: t('common.operationSuccess'),
    message: token,
    type: 'success'
  })
}

const handleVersions = (row: BlogSys) => {
  versionBlogId.value = row.id
  versionPanelVisible.value = true
}

const handleVersionRestored = (version: BlogVersion) => {
  const row = content.value.find((item) => item.id === version.blogId)
  if (!row) return
  row.title = version.title
  row.description = version.description
  row.content = version.content
  row.bodyRef = undefined
  row.link = version.link
  row.hasDraft = false
  row.draftNewer = false
}

const handleStatus = async (row: BlogSys) => {
  const offline = row.status !== Status.BLOCK
  await POST<null>(
    offline ? API_ENDPOINTS.BLOG_ADMIN.OFFLINE(row.id) : API_ENDPOINTS.BLOG_ADMIN.ONLINE(row.id),
    {}
  )
  ElNotification({
    title: t('common.operationSuccess'),
    message: offline ? t('admin.offline') : t('admin.online'),
    type: 'success'
  })
  await searchBlogs()
}

const download = async () => {
  const url = buildCommonUrls.blogDownload({
    keywords: input.value,
    createStart: dateTimeScope.value?.[0],
    createEnd: dateTimeScope.value?.[1]
  })
  await downloadSQLData(DOWNLOAD, url, 'blogs', uploadPercentage, showPercentage)
}

const handleCheck = (row: BlogSys) => {
  router.push({
    name: 'blog',
    params: {
      id: row.id
    }
  })
}

const handleSelectionChange = (val: BlogSys[]) => {
  multipleSelection.value = val
  delBtlStatus.value = val.length === 0
}

const clearQueryBlogs = async () => {
  pageNumber.value = 1
  await searchBlogs()
}

const clearSelect = async () => {
  status.value = ''
  pageNumber.value = 1
  await searchBlogs()
}

const searchBlogsAction = () => {
  pageNumber.value = 1
  searchBlogs()
}

const fetchAdminBlogs = async () => {
  list.keywords = input.value
  list.status = status.value
  list.dates = dateTimeScope.value ? [...dateTimeScope.value] : ['', '']
  const url = buildCommonUrls.blogQuery({
    currentPage: pageNumber.value,
    size: pageSize.value,
    keywords: input.value,
    createStart: dateTimeScope.value?.[0],
    createEnd: dateTimeScope.value?.[1],
    status: status.value,
    compact: true
  })
  return GET<PageAdapter<BlogSys>>(url)
}

const previewUrl = (row: BlogSys) =>
  row.bodyRef
    ? buildQueryUrl(API_ENDPOINTS.BLOG_ADMIN.GET_BLOGS, { previewId: row.id, ...row.bodyRef })
    : undefined

const applyAdminBlogs = (data: PageAdapter<BlogSys>) => {
  content.value = data.content
  totalElements.value = data.totalElements
}

const searchBlogs = async () => {
  await runLatest(fetchAdminBlogs, applyAdminBlogs)
}

const handleSizeChange = async (val: number) => {
  pageSize.value = val
  pageNumber.value = 1
  await searchBlogs()
}

const handleCurrentChange = async (val: number) => {
  pageNumber.value = val
  await searchBlogs()
}

const clearDatePicker = async () => {
  dateTimeScope.value = ['', '']
  pageNumber.value = 1
  await searchBlogs()
}

useUniversalData('admin:blogs', fetchAdminBlogs, applyAdminBlogs, { loading })
</script>

<template>
  <el-form :inline="true" @submit.prevent class="button-form">
    <el-form-item>
      <el-input
        v-model="input"
        :placeholder="t('common.input')"
        clearable
        maxlength="20"
        size="large"
        class="search-input"
        @clear="clearQueryBlogs"
        @keyup.enter="searchBlogsAction"
      />
    </el-form-item>
    <el-form-item>
      <el-date-picker
        v-model="dateTimeScope"
        value-format="YYYY-MM-DDTHH:mm:ss"
        size="large"
        type="datetimerange"
        :single-panel="compact"
        popper-class="article-date-range"
        @clear="clearDatePicker"
        :range-separator="t('admin.dateSeparator')"
        :start-placeholder="t('admin.startDate')"
        :end-placeholder="t('admin.endDate')"
      />
    </el-form-item>
    <el-form-item>
      <el-select
        v-model="status"
        clearable
        :placeholder="t('common.status')"
        size="large"
        @clear="clearSelect"
        style="width: 100px"
      >
        <el-option
          v-for="item in statusOptions"
          :key="item.value"
          :label="item.label"
          :value="item.value"
        />
      </el-select>
    </el-form-item>
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_SEARCH)">
      <el-button
        :type="getButtonType(ButtonAuth.SYS_BLOG_SEARCH)"
        size="large"
        @click="searchBlogsAction"
        >{{ getButtonTitle(ButtonAuth.SYS_BLOG_SEARCH) }}</el-button
      >
    </el-form-item>
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_BATCH_DEL)">
      <el-popconfirm :title="t('common.batchDeleteConfirm')" @confirm="delBatch">
        <template #reference>
          <el-button
            :type="getButtonType(ButtonAuth.SYS_BLOG_BATCH_DEL)"
            size="large"
            :disabled="delBtlStatus"
            >{{ getButtonTitle(ButtonAuth.SYS_BLOG_BATCH_DEL) }}</el-button
          >
        </template>
      </el-popconfirm>
    </el-form-item>
    <el-form-item v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_DOWNLOAD)">
      <el-button
        :type="getButtonType(ButtonAuth.SYS_BLOG_DOWNLOAD)"
        size="large"
        @click="download"
        >{{ getButtonTitle(ButtonAuth.SYS_BLOG_DOWNLOAD) }}</el-button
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
    allow-drag-last-column
    stripe
    @selection-change="handleSelectionChange"
    v-loading="loading"
  >
    <el-table-column type="selection" :fixed="fixSelection" />

    <el-table-column :label="t('common.title')" align="center" prop="title" min-width="180" />
    <el-table-column :label="t('common.description')" align="center" min-width="200">
      <template #default="scope">
        <BlogTextPreview :text="scope.row.description" :max-length="20" />
      </template>
    </el-table-column>

    <el-table-column :label="t('common.content')" align="center" min-width="200">
      <template #default="scope">
        <BlogTextPreview
          :key="previewUrl(scope.row as BlogSys) ?? scope.row.id"
          :text="scope.row.content ?? ''"
          :max-length="30"
          markdown
          :body-url="previewUrl(scope.row as BlogSys)"
        />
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
        <div>{{ t('blog.totalReadCount', { count: scope.row.readCount ?? '—' }) }}</div>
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
        <el-tag v-if="scope.row.hasDraft" type="info" class="draft-tag">
          {{ t('admin.hasDraft') }}
        </el-tag>
      </template>
    </el-table-column>

    <!-- @vue-generic {BlogSys} -->
    <el-table-column
      :fixed="fix"
      class-name="operation-column"
      :label="t('common.operations')"
      :min-width="compact ? 216 : 420"
      align="center"
    >
      <template #default="scope">
        <div class="operation-actions">
          <template v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_CHECK)">
            <el-button
              size="small"
              :type="getButtonType(ButtonAuth.SYS_BLOG_CHECK)"
              @click="handleCheck(scope.row)"
              >{{ getButtonTitle(ButtonAuth.SYS_BLOG_CHECK) }}</el-button
            >
          </template>

          <template v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_EDIT)">
            <el-button
              size="small"
              :type="getButtonType(ButtonAuth.SYS_BLOG_EDIT)"
              @click="handleEdit(scope.row)"
              >{{ getButtonTitle(ButtonAuth.SYS_BLOG_EDIT) }}</el-button
            >
          </template>

          <template v-if="checkButtonAuth(ButtonAuth.SYS_EDIT_VERSIONS)">
            <el-button size="small" type="info" plain @click="handleVersions(scope.row)">
              {{ t('admin.versionHistory') }}
            </el-button>
          </template>

          <template
            v-if="scope.row.status !== Status.DRAFT && checkButtonAuth(ButtonAuth.SYS_EDIT_STATUS)"
          >
            <el-button
              size="small"
              :type="scope.row.status === Status.BLOCK ? 'success' : 'warning'"
              @click="handleStatus(scope.row)"
            >
              {{ scope.row.status === Status.BLOCK ? t('admin.online') : t('admin.offline') }}
            </el-button>
          </template>

          <template
            v-if="
              scope.row.status === Status.BLOCK && checkButtonAuth(ButtonAuth.SYS_BLOG_PASSWORD)
            "
          >
            <el-button
              size="small"
              :type="getButtonType(ButtonAuth.SYS_BLOG_PASSWORD)"
              @click="handlePassword(scope.row)"
              >{{ getButtonTitle(ButtonAuth.SYS_BLOG_PASSWORD) }}</el-button
            >
          </template>

          <template v-if="checkButtonAuth(ButtonAuth.SYS_BLOG_DELETE)">
            <el-popconfirm :title="t('common.deleteConfirm')" @confirm="handleDelete(scope.row)">
              <template #reference>
                <el-button size="small" :type="getButtonType(ButtonAuth.SYS_BLOG_DELETE)">{{
                  getButtonTitle(ButtonAuth.SYS_BLOG_DELETE)
                }}</el-button>
              </template>
            </el-popconfirm>
          </template>
        </div>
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

  <BlogVersionPanel
    v-if="versionBlogId"
    v-model:visible="versionPanelVisible"
    :blog-id="versionBlogId"
    @restored="handleVersionRestored"
  />
</template>

<style scoped>
@import '@/assets/main.css';

.search-input {
  width: 200px;
}

@media (max-width: 680px) {
  .search-input,
  .button-form .el-form-item:has(.search-input, .el-date-editor) {
    width: 100%;
  }

  .button-form :deep(.el-date-editor) {
    width: 100%;
    min-width: 0;
  }
}

.el-pagination {
  margin-top: 10px;
}

.draft-tag {
  margin-left: 4px;
}

:deep(.operation-column) {
  border-left: 1px solid var(--el-border-color);
}

.operation-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.operation-actions :deep(.el-button) {
  flex: 0 0 auto;
}

.operation-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>

<style>
/* The date picker is teleported outside the admin layout. */
.article-date-range .el-date-range-picker {
  max-height: calc(100dvh - 32px);
  overflow: auto;
  overscroll-behavior: contain;
}

.article-date-range .el-date-range-picker.single-panel {
  max-width: calc(100vw - 24px);
}

.article-date-range .single-panel .el-picker-panel__body {
  min-width: 0;
}

.article-date-range .single-panel .el-date-range-picker__editors-wrap {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.article-date-range .single-panel .el-date-range-picker__time-header {
  display: grid;
  gap: 4px;
}

.article-date-range .single-panel .el-date-range-picker__time-header > span:has(> .el-icon) {
  display: flex;
  justify-self: center;
  transform: rotate(90deg);
}

.article-date-range .single-panel .el-time-panel {
  left: auto;
  right: 5px;
}

.article-date-range .single-panel .el-picker-panel__content {
  width: auto;
  margin: 10px;
}
</style>
