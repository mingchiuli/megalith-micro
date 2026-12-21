<script lang="ts" setup>
import { blogsStore, type FirstPageSearch } from '@/stores'
import { useHttp } from '@/http/http'
import type { BlogDesc, SearchPage } from '@/type/entity'
import { Document, Loading, Search } from '@element-plus/icons-vue'
import type { InputInstance } from 'element-plus'
import { buildCommonUrls } from '@/config/apiConfig'
import { sanitizeHighlight } from '@/utils/sanitize'
import { useI18n } from 'vue-i18n'
const { t } = useI18n()
const { GET } = useHttp()
const props = defineProps<{ keywords: string }>()
const emit = defineEmits<{ search: [keywords: string]; select: [item: BlogDesc] }>()
const hint = ref<'noSearchResults' | 'suggestionsUnavailable'>()
const searchDialogVisible = defineModel<boolean>('searchDialogVisible')
const suggestionList = ref<BlogDesc[]>([])

const input = useTemplateRef<InputInstance>('input')
const query = ref('')
const active = ref(-1)
const pending = ref(false)
const listId = useId()
const feed = blogsStore()
let firstPage: FirstPageSearch | undefined

// Editing or dismissing the palette must not replace the feed behind it.
watch(
  searchDialogVisible,
  (visible) => {
    if (visible) query.value = props.keywords
  },
  { immediate: true }
)

watch([query, searchDialogVisible], ([value, visible], _, onCleanup) => {
  active.value = -1
  suggestionList.value = []
  hint.value = undefined
  pending.value = false
  const term = value.trim()
  if (!visible || !term || term === props.keywords) return

  const controller = new AbortController()
  const timer = setTimeout(async () => {
    pending.value = true
    try {
      const url = buildCommonUrls.searchQuery(term, 1)
      const result = GET<SearchPage<BlogDesc>>(url, { signal: controller.signal })
      firstPage = { term, result, controller, expires: Date.now() + 5000 }
      const page = await result
      if (firstPage?.controller !== controller) return
      suggestionList.value = page.content
      if (!page.content.length) hint.value = 'noSearchResults'
    } catch {
      if (firstPage?.controller !== controller) return
      hint.value = 'suggestionsUnavailable'
      firstPage = undefined
      pending.value = false
    } finally {
      if (firstPage?.controller === controller) pending.value = false
    }
  }, 300)
  onCleanup(() => {
    clearTimeout(timer)
    if (firstPage?.controller === controller) {
      firstPage = undefined
      controller.abort()
    }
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
  emit('select', item)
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

const submit = () => {
  const selected = suggestionList.value[active.value]
  if (selected) return handleSelect(selected)
  const term = query.value.trim()
  if (!term) return
  if (firstPage?.term === term && firstPage.expires > Date.now()) {
    feed.submitSearch(firstPage)
    firstPage = undefined
  }
  searchDialogVisible.value = false
  emit('search', term)
}
</script>

<template>
  <el-dialog
    v-model="searchDialogVisible"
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
        maxlength="20"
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
    <p v-if="hint" class="search-hint" role="status">{{ t(`blog.${hint}`) }}</p>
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
  border-radius: var(--surface-radius);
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
.search-hint {
  margin: 0;
  padding: 0 20px 16px;
  color: var(--el-text-color-secondary);
}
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
  width: 38px;
  height: 34px;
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
  background: var(--accent-fill);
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
