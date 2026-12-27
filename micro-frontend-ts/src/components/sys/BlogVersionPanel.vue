<script lang="ts" setup>
import { compareVersions } from '@/utils/compareVersions'
import type { DiffLine } from '@/utils/versionDiff'
import { getCurrentInstance } from 'vue'
import { useI18n } from 'vue-i18n'
import { useHttp } from '@/http/http'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import {
  ButtonAuth,
  type BlogVersion,
  type BlogVersionSummary,
  type BlogVersionComparison,
  type PageAdapter
} from '@/type/entity'
import { checkButtonAuth } from '@/utils/permissions'

const props = defineProps<{
  blogId: number
  visible: boolean
}>()
const emit = defineEmits<{
  'update:visible': [visible: boolean]
  restored: [version: BlogVersion]
}>()

const { t } = useI18n()
const appContext = getCurrentInstance()?.appContext
const { GET, POST } = useHttp()
const visible = computed({
  get: () => props.visible,
  set: (value: boolean) => emit('update:visible', value)
})
const loading = ref(false)
const keyword = ref('')
const page = ref(1)
const pageSize = 10
const total = ref(0)
const versions = ref<BlogVersionSummary[]>([])
const comparison = ref<BlogVersionComparison>()
const compareVisible = ref(false)
const compareLoading = ref(false)
const viewVisible = ref(false)
const viewLoading = ref(false)
const selectedVersion = ref<BlogVersion>()
const restoringVersionId = ref<number>()
const mode = ref<'split' | 'unified'>('split')
let versionRequest = 0

let previewRequest: AbortController | undefined
let compareRequest: AbortController | undefined
const lines = shallowRef<DiffLine[] | null>([])
const diffPage = ref(1)
const linesPerPage = 200
const offset = computed(() => (diffPage.value - 1) * linesPerPage)
const pageLines = computed(() => lines.value?.slice(offset.value, offset.value + linesPerPage))

watch(
  viewVisible,
  (open) => {
    if (!open) previewRequest?.abort()
  },
  { flush: 'sync' }
)
watch(
  compareVisible,
  (open) => {
    if (!open) compareRequest?.abort()
  },
  { flush: 'sync' }
)
onBeforeUnmount(() => {
  versionRequest++
  previewRequest?.abort()
  compareRequest?.abort()
})

const loadVersions = async () => {
  if (!props.blogId) return
  const request = ++versionRequest
  loading.value = true
  try {
    const url = buildQueryUrl(API_ENDPOINTS.BLOG_ADMIN.GET_VERSIONS(props.blogId), {
      currentPage: page.value,
      size: pageSize,
      keywords: keyword.value.trim()
    })
    const data = await GET<PageAdapter<BlogVersionSummary>>(url)
    if (request !== versionRequest) return
    versions.value = data.content
    total.value = data.totalElements
  } catch {
    if (request !== versionRequest) return
    versions.value = []
    total.value = 0
  } finally {
    if (request === versionRequest) loading.value = false
  }
}

const compareWithPrevious = async (version: BlogVersionSummary) => {
  compareRequest?.abort()
  compareRequest = new AbortController()
  const { signal } = compareRequest
  comparison.value = undefined
  lines.value = []
  diffPage.value = 1
  compareLoading.value = true
  compareVisible.value = true
  try {
    const result = await GET<BlogVersionComparison>(
      API_ENDPOINTS.BLOG_ADMIN.COMPARE_VERSION(props.blogId, version.id),
      { signal }
    )
    if (signal.aborted) return
    const rows = await compareVersions(result.previous.content, result.current.content, signal)
    if (signal.aborted) return
    comparison.value = result
    lines.value = rows
  } catch {
    if (!signal.aborted) compareVisible.value = false
  } finally {
    if (!signal.aborted) compareLoading.value = false
  }
}

const viewVersion = async (version: BlogVersionSummary) => {
  previewRequest?.abort()
  previewRequest = new AbortController()
  const { signal } = previewRequest
  selectedVersion.value = undefined
  viewLoading.value = true
  viewVisible.value = true
  try {
    const result = await GET<BlogVersion>(
      API_ENDPOINTS.BLOG_ADMIN.GET_VERSION(props.blogId, version.id),
      { signal }
    )
    if (!signal.aborted) selectedVersion.value = result
  } catch {
    if (!signal.aborted) viewVisible.value = false
  } finally {
    if (!signal.aborted) viewLoading.value = false
  }
}

const restoreVersion = async (version: BlogVersionSummary) => {
  const confirmed = await ElMessageBox.confirm(
    t('admin.restoreVersionConfirm', { version: version.versionNo }),
    t('common.confirm'),
    { type: 'warning' },
    appContext
  ).catch(() => false)
  if (!confirmed || version.blogId !== props.blogId || restoringVersionId.value !== undefined)
    return
  restoringVersionId.value = version.id
  try {
    const preview = selectedVersion.value
    const cached =
      preview?.blogId === version.blogId && preview.id === version.id ? preview : undefined
    const publish = API_ENDPOINTS.BLOG_ADMIN.PUBLISH(version.blogId)
    const url = cached
      ? publish
      : buildQueryUrl(publish, { bootstrap: true, revisionId: version.id })
    const committed = await POST<BlogVersion | null>(url, { revisionId: version.id })
    if (version.blogId === props.blogId) {
      versions.value = versions.value.map((item) => ({
        ...item,
        currentPublished: item.id === version.id
      }))
    }
    // Older servers return no data. A failed readback must never prompt a second publish.
    const restored =
      committed ??
      cached ??
      (await GET<BlogVersion>(
        API_ENDPOINTS.BLOG_ADMIN.GET_VERSION(version.blogId, version.id)
      ).catch(() => undefined))
    if (restored) emit('restored', restored)
    ElNotification({
      title: t('common.operationSuccess'),
      message: t('admin.restoreVersion'),
      type: 'success'
    })
  } catch {
    ElNotification({
      title: t('common.operationFailed'),
      message: t('admin.restoreVersionFailed'),
      type: 'error'
    })
  } finally {
    if (restoringVersionId.value === version.id) restoringVersionId.value = undefined
  }
}

const changedFields = computed(() => {
  if (!comparison.value) return []
  const { previous, current } = comparison.value
  return [
    ['title', previous.title, current.title],
    ['description', previous.description, current.description],
    ['link', previous.link, current.link],
    ['renderMode', previous.renderMode, current.renderMode]
  ].filter(([, left, right]) => left !== right)
})

const searchVersions = () => {
  page.value = 1
  void loadVersions()
}

const resetPanel = () => {
  versionRequest++
  lines.value = []
  keyword.value = ''
  page.value = 1
  total.value = 0
  versions.value = []
  comparison.value = undefined
  compareVisible.value = false
  compareLoading.value = false
  viewVisible.value = false
  viewLoading.value = false
  selectedVersion.value = undefined
  mode.value = 'split'
}

watch(
  [visible, () => props.blogId],
  ([isVisible, blogId], [wasVisible, previousBlogId]) => {
    if (isVisible && wasVisible && blogId === previousBlogId) return
    resetPanel()
    if (isVisible) void loadVersions()
  },
  { immediate: true }
)
</script>

<template>
  <el-drawer
    v-model="visible"
    class="version-history"
    size="min(720px, 50vw)"
    header-class="version-history-header"
  >
    <template #header="{ titleId, titleClass }">
      <span :id="titleId" :class="titleClass" class="visually-hidden">
        {{ t('admin.versionHistory') }}
      </span>
    </template>
    <div class="toolbar">
      <el-input
        v-model="keyword"
        clearable
        :placeholder="t('common.input')"
        class="version-search"
        @keyup.enter="searchVersions"
      />
      <el-button @click="searchVersions">{{ t('common.search') }}</el-button>
    </div>
    <el-table v-loading="loading" :data="versions" border>
      <el-table-column prop="versionNo" :label="t('admin.versionNo')" width="80" />
      <el-table-column :label="t('common.status')" width="110">
        <template #default="{ row }">
          <el-tag v-if="row.currentPublished" type="success">
            {{ t('admin.currentPublished') }}
          </el-tag>
          <el-tag v-else-if="!row.firstPublishedAt" type="info">
            {{ t('common.draft') }}
          </el-tag>
          <el-tag v-else type="warning">{{ t('admin.historicalPublished') }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="createdAt" :label="t('common.updatedAt')" width="170" />
      <el-table-column :label="t('common.operations')" width="320">
        <template #default="{ row }">
          <div class="version-actions">
            <el-button
              v-if="checkButtonAuth(ButtonAuth.SYS_EDIT_VERSION_VIEW)"
              size="small"
              @click="viewVersion(row as BlogVersionSummary)"
            >
              {{ t('common.view') }}
            </el-button>
            <el-button
              v-if="
                row.firstPublishedAt &&
                !row.currentPublished &&
                checkButtonAuth(ButtonAuth.SYS_EDIT_RESTORE_VERSION)
              "
              size="small"
              type="primary"
              :loading="restoringVersionId === row.id"
              @click="restoreVersion(row as BlogVersionSummary)"
            >
              {{ t('admin.restoreVersion') }}
            </el-button>
            <el-button
              v-if="checkButtonAuth(ButtonAuth.SYS_EDIT_VERSION_COMPARE)"
              size="small"
              :disabled="row.versionNo <= 1"
              @click="compareWithPrevious(row as BlogVersionSummary)"
            >
              {{ t('admin.comparePrevious') }}
            </el-button>
          </div>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="page"
      :pager-count="5"
      :page-size="pageSize"
      :total="total"
      layout="prev, pager, next, total"
      @current-change="loadVersions"
    />
  </el-drawer>

  <el-dialog v-model="viewVisible" width="75%" :title="t('admin.versionView')">
    <el-skeleton :loading="viewLoading" animated :rows="10">
      <template #default>
        <template v-if="selectedVersion">
          <el-descriptions :column="2" border>
            <el-descriptions-item :label="t('admin.versionNo')">
              {{ selectedVersion.versionNo }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('admin.versionOrigin')">
              {{ selectedVersion.origin }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('common.title')">
              {{ selectedVersion.title }}
            </el-descriptions-item>
            <el-descriptions-item :label="t('common.createdAt')">
              {{ selectedVersion.createdAt }}
            </el-descriptions-item>
          </el-descriptions>
          <pre class="version-content">{{ selectedVersion.content }}</pre>
        </template>
      </template>
    </el-skeleton>
  </el-dialog>

  <el-dialog
    v-model="compareVisible"
    width="90%"
    :title="
      t('admin.versionCompare', {
        from: comparison?.previous.versionNo,
        to: comparison?.current.versionNo
      })
    "
  >
    <el-skeleton :loading="compareLoading" animated :rows="12">
      <template #default>
        <el-radio-group v-if="lines" v-model="mode" class="compare-mode">
          <el-radio-button value="split">{{ t('admin.splitDiff') }}</el-radio-button>
          <el-radio-button value="unified">{{ t('admin.unifiedDiff') }}</el-radio-button>
        </el-radio-group>
        <el-descriptions v-if="changedFields.length" :column="1" border class="metadata-diff">
          <el-descriptions-item
            v-for="[field, before, after] in changedFields"
            :key="String(field)"
            :label="String(field)"
          >
            <span class="removed">{{ before || '∅' }}</span>
            <span class="arrow">→</span>
            <span class="added">{{ after || '∅' }}</span>
          </el-descriptions-item>
        </el-descriptions>

        <template v-if="!lines && comparison">
          <el-alert type="info" :closable="false" :title="t('admin.diffLimited')" />
          <h4>{{ t('admin.previousVersion') }}</h4>
          <pre class="version-content">{{ comparison.previous.content }}</pre>
          <h4>{{ t('admin.currentVersion') }}</h4>
          <pre class="version-content">{{ comparison.current.content }}</pre>
        </template>
        <div v-else-if="mode === 'split'" :key="diffPage" class="diff-grid">
          <div class="diff-header">{{ t('admin.previousVersion') }}</div>
          <div class="diff-header">{{ t('admin.currentVersion') }}</div>
          <template v-for="(line, index) in pageLines" :key="index">
            <div :class="['diff-line', line.kind === 'added' ? 'empty' : line.kind]">
              <span class="line-number">{{ offset + index + 1 }}</span
              >{{ line.kind === 'added' ? '' : line.text }}
            </div>
            <div :class="['diff-line', line.kind === 'removed' ? 'empty' : line.kind]">
              <span class="line-number">{{ offset + index + 1 }}</span
              >{{ line.kind === 'removed' ? '' : line.text }}
            </div>
          </template>
        </div>

        <div v-else :key="`unified-${diffPage}`" class="diff-unified">
          <div v-for="(line, index) in pageLines" :key="index" :class="['diff-line', line.kind]">
            <span class="line-number">{{ offset + index + 1 }}</span
            >{{ line.kind === 'added' ? '+' : line.kind === 'removed' ? '-' : ' ' }} {{ line.text }}
          </div>
        </div>
        <el-pagination
          v-if="lines && lines.length > linesPerPage"
          v-model:current-page="diffPage"
          :aria-label="t('admin.diffPage')"
          :page-size="linesPerPage"
          :total="lines.length"
          layout="prev, pager, next"
        />
      </template>
    </el-skeleton>
  </el-dialog>
</template>

<style scoped>
.version-history {
  min-width: min(100vw, 32rem);
}

.el-pagination {
  flex-wrap: wrap;
  row-gap: 8px;
}

.el-pagination :deep(.el-pager) {
  flex-wrap: wrap;
}

.el-descriptions {
  overflow-x: auto;
  overflow-wrap: anywhere;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}

.version-search {
  width: 320px;
  max-width: 100%;
}

.version-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.version-actions :deep(.el-button) {
  flex: 0 0 auto;
}

.version-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

:deep(.version-history-header) {
  margin-bottom: 14px;
}

.version-content {
  max-height: 60vh;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

.compare-mode {
  margin-bottom: 14px;
}

.metadata-diff {
  margin-bottom: 14px;
}

.diff-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(14rem, 1fr));
  border: 1px solid var(--el-border-color);
  max-height: 65vh;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 13px;
}

.diff-unified {
  border: 1px solid var(--el-border-color);
  max-height: 65vh;
  overflow: auto;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 13px;
}

.diff-header {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 8px;
  font-weight: 600;
  background: var(--el-fill-color-light);
  border-bottom: 1px solid var(--el-border-color);
}

.diff-line {
  min-height: 22px;
  padding: 2px 8px;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.removed {
  background: color-mix(in srgb, var(--el-color-danger) 18%, transparent);
}

.added {
  background: color-mix(in srgb, var(--el-color-success) 18%, transparent);
}

.empty {
  background: var(--el-fill-color-lighter);
}

.same {
  background: var(--el-bg-color);
}

.line-number {
  display: inline-block;
  width: 42px;
  margin-right: 8px;
  color: var(--el-text-color-secondary);
  text-align: right;
  user-select: none;
}

.arrow {
  margin: 0 10px;
  color: var(--el-text-color-secondary);
}
</style>
