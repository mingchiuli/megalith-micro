<script lang="ts" setup>
import { useHttp } from '@/http/http'
import type { BlogDesc, PageAdapter, SearchPage } from '@/type/entity'
import { Document, Loading, Search } from '@element-plus/icons-vue'
import type { InputInstance } from 'element-plus'
import { blogsStore } from '@/stores'
import { buildCommonUrls } from '@/config/apiConfig'
import { sanitizeHighlight } from '@/utils/sanitize'
import { useI18n } from 'vue-i18n'
const { t } = useI18n()
const { GET } = useHttp()
const router = useRouter()
const emit = defineEmits<{
  transSearchData: [payload: PageAdapter<BlogDesc>]
  searchError: [payload: void]
}>()

const { keywords } = storeToRefs(blogsStore())
const loading = defineModel<boolean>('loading')
const searchDialogVisible = defineModel<boolean>('searchDialogVisible')
const suggestionList = ref<BlogDesc[]>([])

const search = async (
  queryString: string,
  currentPage: number,
  allInfo: boolean,
  signal: AbortSignal
): Promise<SearchPage<BlogDesc>> => {
  const url = buildCommonUrls.searchQuery({
    keywords: queryString,
    currentPage,
    allInfo
  })
  return GET<SearchPage<BlogDesc>>(url, { signal })
}

const input = useTemplateRef<InputInstance>('input')
const query = ref('')
const active = ref(-1)
const pending = ref(false)
const listId = useId()
let fullSearchController: AbortController | null = null

// Editing or dismissing the palette must not replace the feed behind it.
watch(
  searchDialogVisible,
  (visible) => {
    if (visible) query.value = keywords.value
  },
  { immediate: true }
)

watch([query, searchDialogVisible], ([value, visible], _, onCleanup) => {
  active.value = -1
  suggestionList.value = []
  pending.value = false
  const term = value.trim()
  if (!visible || !term || term === keywords.value) return

  const controller = new AbortController()
  const timer = setTimeout(async () => {
    pending.value = true
    try {
      const page = await search(term, 1, false, controller.signal)
      if (!controller.signal.aborted) suggestionList.value = page.content
    } catch {
      // Full search remains available when suggestions fail.
    } finally {
      if (!controller.signal.aborted) pending.value = false
    }
  }, 300)
  onCleanup(() => {
    clearTimeout(timer)
    controller.abort()
  })
})

// Element Plus focuses the dialog container on the next tick.
const focusQuery = () => {
  requestAnimationFrame(() => {
    if (searchDialogVisible.value) input.value?.select()
  })
}

const handleSelect = (item: BlogDesc) => {
  searchDialogVisible.value = false
  void router.push({ name: 'blog', params: { id: item.id } })
}

const navigate = async (event: KeyboardEvent) => {
  if (event.isComposing || !suggestionList.value.length) return
  if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return
  event.preventDefault()
  active.value =
    event.key === 'ArrowDown'
      ? Math.min(active.value + 1, suggestionList.value.length - 1)
      : Math.max(active.value - 1, -1)
  await nextTick()
  document.getElementById(`${listId}-${active.value}`)?.scrollIntoView({ block: 'nearest' })
}

const searchAllInfo = async (queryString: string, currentPage = 1) => {
  if (!queryString) return
  if (currentPage === 1) {
    searchDialogVisible.value = false
    keywords.value = queryString
    blogsStore().searchPageNum = 1
  }

  fullSearchController?.abort()
  const controller = new AbortController()
  fullSearchController = controller
  try {
    loading.value = true
    const page: PageAdapter<BlogDesc> = await search(
      queryString,
      currentPage,
      true,
      controller.signal
    )
    if (!controller.signal.aborted) emit('transSearchData', page)
  } catch {
    if (!controller.signal.aborted) emit('searchError')
  } finally {
    if (fullSearchController === controller) {
      fullSearchController = null
      loading.value = false
    }
  }
}

const submit = () => {
  const selected = suggestionList.value[active.value]
  if (selected) handleSelect(selected)
  else void searchAllInfo(query.value.trim())
}

const cancelSearch = () => {
  fullSearchController?.abort()
  fullSearchController = null
  loading.value = false
}

onBeforeUnmount(() => fullSearchController?.abort())
defineExpose({ searchAllInfo, cancelSearch })
</script>

<template>
  <el-dialog
    v-model="searchDialogVisible"
    append-to-body
    class="article-spotlight"
    modal-class="article-spotlight-mask"
    :title="t('blog.searchArticles')"
    width="min(640px, calc(100% - 32px))"
    top="clamp(20px, 18dvh, 180px)"
    @open-auto-focus="focusQuery"
  >
    <form class="search-bar" @submit.prevent="submit" @keydown="navigate">
      <el-icon class="magnifier"><Search /></el-icon>
      <el-input
        ref="input"
        v-model="query"
        clearable
        autocomplete="off"
        enterkeyhint="search"
        container-role="combobox"
        aria-autocomplete="list"
        :aria-label="t('blog.searchArticles')"
        :aria-controls="listId"
        :aria-expanded="suggestionList.length > 0"
        :aria-activedescendant="active >= 0 ? `${listId}-${active}` : undefined"
        :placeholder="t('blog.searchPlaceholder')"
      />
      <button type="submit" :aria-label="t('common.confirm')" :disabled="!query.trim()">
        <el-icon v-if="pending" class="is-loading"><Loading /></el-icon>
        <span v-else aria-hidden="true">↵</span>
      </button>
    </form>
    <ul
      v-show="suggestionList.length"
      :id="listId"
      class="suggestions"
      role="listbox"
      :aria-label="t('blog.searchSuggestions')"
    >
      <li
        v-for="(item, index) in suggestionList"
        :id="`${listId}-${index}`"
        :key="item.id"
        role="option"
        :aria-selected="active === index"
        @click="handleSelect(item)"
      >
        <el-icon><Document /></el-icon>
        <div class="excerpt">
          <strong
            v-if="item.highlight?.title?.length"
            v-html="sanitizeHighlight(item.highlight.title.join(' … '))"
          />
          <strong v-else>{{ item.title }}</strong>
          <span v-for="field in ['description', 'content'] as const" :key="field">
            <template v-if="item.highlight?.[field]?.length">
              {{ t(`common.${field}`) }} ·
              <span v-html="sanitizeHighlight(item.highlight[field].join(' … '))" />
            </template>
          </span>
        </div>
        <span v-if="active === index" aria-hidden="true">↵</span>
      </li>
    </ul>
  </el-dialog>
</template>

<style>
.article-spotlight-mask.el-overlay {
  background: rgb(0 0 0 / 22%);
  backdrop-filter: blur(5px);
}

.article-spotlight.el-dialog {
  padding: 0;
  border-radius: 20px;
  border: 1px solid var(--el-border-color-light);
  background: color-mix(in srgb, var(--el-bg-color-overlay) 92%, transparent);
  backdrop-filter: blur(32px) saturate(160%);
  box-shadow:
    0 18px 64px rgb(0 0 0 / 24%),
    inset 0 1px rgb(255 255 255 / 12%);
  overflow: hidden;
}

.article-spotlight .el-dialog__header {
  padding: 0;
}
.article-spotlight .el-dialog__title {
  display: none;
}
.article-spotlight .el-dialog__headerbtn {
  top: 10px;
  right: 4px;
}
</style>

<style scoped>
.search-bar,
.suggestions li {
  display: flex;
  align-items: center;
  gap: 12px;
}
.search-bar {
  height: 68px;
  padding: 0 52px 0 20px;
}
.magnifier {
  font-size: 27px;
  color: var(--el-text-color-secondary);
}
.search-bar :deep(.el-input__wrapper) {
  background: none;
  box-shadow: none;
  padding: 0;
}
.search-bar :deep(input) {
  font-size: clamp(17px, 4vw, 24px);
  color: var(--el-text-color-primary);
  caret-color: var(--el-color-primary);
}
.search-bar button {
  display: grid;
  place-items: center;
  flex: none;
  width: 34px;
  height: 28px;
  border: 1px solid var(--el-border-color);
  border-radius: 7px;
  background: var(--el-fill-color-light);
  color: var(--el-text-color-regular);
  font-size: 19px;
  cursor: pointer;
}
.search-bar button:disabled {
  color: var(--el-text-color-placeholder);
  cursor: default;
}
.search-bar button:enabled:hover,
.suggestions li[aria-selected='true'] {
  color: white;
  background: color-mix(in srgb, var(--el-color-primary) 72%, #003477);
}
.suggestions {
  margin: 0;
  padding: 8px;
  border-top: 1px solid var(--el-border-color-light);
  max-height: min(46dvh, 380px);
  overflow-y: auto;
  overscroll-behavior: contain;
}
.suggestions li {
  padding: 10px 14px;
  border-radius: 10px;
  cursor: pointer;
  color: var(--el-text-color-primary);
}
.suggestions li:hover:not([aria-selected='true']) {
  background: var(--el-fill-color);
}
.suggestions .el-icon {
  font-size: 21px;
}
.excerpt {
  flex: 1;
  min-width: 0;
}
.excerpt > * {
  display: block;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.excerpt strong {
  font-size: 15px;
}
.excerpt > span {
  opacity: 0.9;
  font-size: 13px;
}
.excerpt :deep(:is(mark, em)) {
  color: inherit;
  font-style: normal;
  background: rgb(255 196 40 / 32%);
  border-radius: 3px;
}
@media (max-width: 540px) {
  .search-bar {
    gap: 8px;
    padding-left: 12px;
    padding-right: 44px;
  }
  .magnifier {
    font-size: 21px;
  }
}
</style>
