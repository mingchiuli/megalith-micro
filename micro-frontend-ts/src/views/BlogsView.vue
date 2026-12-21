<script lang="ts" setup>
import type { BlogDesc, RecommendationFeed, SearchPage } from '@/type/entity'
import { useHttp } from '@/http/http'
import {
  loginStateStore,
  tabStore,
  blogsStore,
  menuStore,
  themeStore,
  type FeedSnapshot
} from '@/stores'
import InfiniteScrollFooter from '@/components/InfiniteScrollFooter.vue'
import { Status } from '@/type/entity'
import { buildCommonUrls } from '@/config/apiConfig'
import { Moon, Sunny } from '@element-plus/icons-vue'
import { sanitizeHighlight } from '@/utils/sanitize'
import { useUniversalData } from '@/composables'

type FeedPayload =
  | { kind: 'recommendations'; feed: RecommendationFeed }
  | { kind: 'search'; page: SearchPage<BlogDesc> }

const { GET } = useHttp()
const router = useRouter()
const route = useRoute()
const searchDialogVisible = ref(false)
const readTokenDialogVisible = ref(false)
const blogId = ref(0)
const { login } = storeToRefs(loginStateStore())
const theme = themeStore()
const { isDark } = storeToRefs(theme)

// App keys this view by the URL. A new query owns a new request and pagination state.
const keywords = typeof route.query.q === 'string' ? route.query.q.trim() : ''
const path = route.fullPath
const position = import.meta.env.SSR ? undefined : history.state?.position
const historyFeed = blogsStore()
const restored = typeof position === 'number' ? historyFeed.take(path, position) : undefined
const feed = shallowRef<FeedSnapshot>(restored ?? { cards: [], page: 0, hasMore: false })
const hasContent = computed(() => feed.value.cards.length > 0)
const requestLoading = ref(!restored)
const loadingMore = ref(false)
const failedRequest = ref<'first' | 'more'>()
const controller = new AbortController()

const fetchPage = async (page: number, cursor?: string): Promise<FeedPayload> => {
  const config = { signal: controller.signal }
  if (keywords) {
    const submitted = page === 1 ? historyFeed.takeSearch(keywords) : undefined
    if (submitted) {
      controller.signal.addEventListener('abort', () => submitted.controller.abort(), {
        once: true
      })
      return { kind: 'search', page: await submitted.result }
    }
    const url = buildCommonUrls.searchQuery(keywords, page)
    return { kind: 'search', page: await GET<SearchPage<BlogDesc>>(url, config) }
  }
  return {
    kind: 'recommendations',
    feed: await GET<RecommendationFeed>(buildCommonUrls.recommendationFeed(cursor), config)
  }
}

const applyPage = (result: FeedPayload) => {
  if (controller.signal.aborted) return
  let next: FeedSnapshot
  if (result.kind === 'search') {
    const { content, pageNumber, pageSize, last } = result.page
    next = {
      cards: content,
      page: pageNumber,
      hasMore: last === undefined ? content.length >= pageSize : !last
    }
  } else {
    const { content, restart, nextCursor, hasMore } = result.feed
    next = {
      cards: content.map((item) => ({ ...item, status: Status.NORMAL })),
      page: restart ? 1 : feed.value.page + 1,
      cursor: nextCursor,
      hasMore: hasMore && Boolean(nextCursor)
    }
  }
  if (next.page > 1) {
    const ids = new Set(feed.value.cards.map((item) => item.id))
    next.cards = [...feed.value.cards, ...next.cards.filter((item) => !ids.has(item.id))]
  }
  feed.value = next
  failedRequest.value = undefined
}

const loadFirst = async () => {
  try {
    return await fetchPage(1)
  } catch (error) {
    failedRequest.value = 'first'
    throw error
  }
}

const initialKey = keywords ? `blog-feed:search:${keywords}:1` : 'blog-feed:recommendations:1'
const initial = restored
  ? undefined
  : useUniversalData(initialKey, loadFirst, applyPage, { loading: requestLoading })

const loadMore = async () => {
  if (requestLoading.value || loadingMore.value || failedRequest.value || !feed.value.hasMore)
    return
  loadingMore.value = true
  try {
    applyPage(await fetchPage(feed.value.page + 1, feed.value.cursor))
  } catch {
    failedRequest.value = 'more'
  } finally {
    loadingMore.value = false
  }
}

const retryFeed = () => {
  const failed = failedRequest.value
  failedRequest.value = undefined
  if (failed === 'more') void loadMore()
  if (failed === 'first') void initial?.refresh().catch(() => undefined)
}

const setQuery = (value: string) => {
  if (value === keywords) {
    if (failedRequest.value) retryFeed()
    return
  }
  void router.push({ name: 'blogs', query: { ...route.query, q: value || undefined } })
}

const isPublic = (item: BlogDesc) =>
  item.status === Status.NORMAL || item.status === Status.SENSITIVE_FILTER
const selectArticle = (item: BlogDesc) => {
  if (isPublic(item)) void router.push({ name: 'blog', params: { id: item.id } })
  else {
    blogId.value = item.id
    readTokenDialogVisible.value = true
  }
}

const openSearchShortcut = (event: KeyboardEvent) => {
  if (
    !(event.metaKey || event.ctrlKey) ||
    event.key.toLowerCase() !== 'k' ||
    event.altKey ||
    event.shiftKey ||
    event.isComposing ||
    readTokenDialogVisible.value
  )
    return
  event.preventDefault()
  searchDialogVisible.value = true
}

onMounted(() => {
  theme.initTheme()
  window.addEventListener('keydown', openSearchShortcut)
})

onBeforeUnmount(() => {
  controller.abort()
  window.removeEventListener('keydown', openSearchShortcut)
  if (
    route.name === 'blog' &&
    typeof position === 'number' &&
    hasContent.value &&
    !failedRequest.value
  ) {
    historyFeed.remember(path, position, feed.value)
  }
})

const highlighted = (label: string, html: string) => sanitizeHighlight(label + html)

const goToBack = () => {
  const name = tabStore().editableTabsValue || menuStore().menuTree?.name
  void router.push(name ? { name } : '/backend')
}
</script>

<template>
  <div class="front">
    <ReadTokenItem v-model:read-token-dialog-visible="readTokenDialogVisible" :blog-id="blogId" />
    <div class="feed-toolbar">
      <el-link type="success" size="large" class="door" v-if="login" @click="goToBack">{{
        $t('blog.enterAdmin')
      }}</el-link>
      <el-link class="door" type="warning" v-if="keywords" link @click="setQuery('')">{{
        $t('common.back')
      }}</el-link>
      <div class="search-father">
        <el-button
          class="search-button"
          aria-keyshortcuts="Meta+k Control+k"
          @click="searchDialogVisible = true"
          type="primary"
          >{{ $t('common.search') }}</el-button
        >
        <el-button
          class="theme-button"
          @click="theme.toggleTheme"
          :icon="isDark ? Sunny : Moon"
          circle
        />
        <SearchItem
          :keywords="keywords"
          @search="setQuery"
          @select="selectArticle"
          v-model:search-dialog-visible="searchDialogVisible"
        />
      </div>
    </div>

    <section class="description">
      <el-skeleton class="blogs-skeleton" animated :loading="requestLoading">
        <template #template>
          <div v-for="i in 3" :key="i" class="feed-placeholder">
            <el-skeleton-item variant="text" />
            <el-skeleton-item variant="h3" />
            <el-skeleton-item variant="p" />
            <el-skeleton-item variant="p" />
          </div>
        </template>
        <el-timeline>
          <el-timeline-item
            v-for="blog in feed.cards"
            :key="blog.id"
            :timestamp="blog.created"
            placement="top"
            type="primary"
          >
            <el-card shadow="never">
              <el-image v-if="blog.link" :key="blog.link" :src="blog.link" fit="cover"></el-image>
              <p v-if="blog.score">
                {{ $t('blog.searchScore', { score: blog.score }) }}
              </p>
              <router-link
                v-if="isPublic(blog)"
                class="title"
                :to="{ name: 'blog', params: { id: blog.id } }"
                >{{ blog.title }}</router-link
              >
              <button v-else type="button" class="title" @click="selectArticle(blog)">
                {{ blog.title }}
              </button>
              <p v-if="!blog.highlight">{{ blog.description }}</p>
              <template v-if="blog.highlight?.title">
                <p
                  v-for="(title, key) in blog.highlight.title"
                  v-bind:key="key"
                  v-html="highlighted(`${$t('common.title')}: `, title)"
                ></p>
              </template>
              <template v-if="blog.highlight?.description">
                <p
                  v-for="(description, key) in blog.highlight.description"
                  v-bind:key="key"
                  v-html="highlighted(`${$t('common.description')}: `, description)"
                ></p>
              </template>
              <template v-if="blog.highlight?.content">
                <p
                  v-for="(content, key) in blog.highlight.content"
                  v-bind:key="key"
                  v-html="highlighted(`${$t('common.content')}: `, content)"
                ></p>
              </template>
            </el-card>
          </el-timeline-item>
        </el-timeline>
      </el-skeleton>
      <p v-if="!requestLoading && !hasContent && !failedRequest" class="feed-empty">
        {{ keywords ? $t('blog.noSearchResults') : $t('blog.noRecommendations') }}
      </p>
    </section>

    <InfiniteScrollFooter
      v-if="(hasContent || failedRequest) && !requestLoading"
      :loading="loadingMore"
      :has-more="feed.hasMore"
      :error="!!failedRequest"
      :loading-text="$t('blog.loadingMore')"
      :error-text="$t('blog.loadMoreFailed')"
      :retry-text="$t('blog.retry')"
      :end-text="$t('blog.noMore')"
      @load="loadMore"
      @retry="retryFeed"
    />
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.feed-toolbar,
.search-father {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.feed-toolbar {
  margin-bottom: 32px;
}

.search-father {
  margin-left: auto;
}

.search-father .el-button {
  margin: 0;
  height: 44px;
}

.search-father .theme-button {
  width: 44px;
  font-size: 18px;
  padding: 0;
}

.search-button {
  padding-inline: 24px;
  font-weight: 600;
}

.feed-empty {
  padding: 28px 0;
  color: var(--el-text-color-secondary);
  text-align: center;
}

.feed-placeholder {
  display: grid;
  gap: 12px;
  margin: 0 0 40px clamp(26px, 4vw, 38px);
}

.feed-placeholder > :first-child {
  width: 6rem;
}

.feed-placeholder > :nth-child(2) {
  height: 26px;
  width: 65%;
}

.feed-placeholder > :last-child {
  width: 80%;
}

.el-timeline {
  padding: 0 0 0 4px;
  margin: 0;
}

.el-timeline :deep(.el-timeline-item__tail) {
  border-width: 1px;
  border-color: var(--el-border-color-light);
}

.el-timeline :deep(.el-timeline-item__node) {
  box-shadow: 0 0 0 4px var(--el-color-primary-light-9);
  border: 2px solid var(--el-bg-color);
}

.el-timeline :deep(.el-timeline-item__wrapper) {
  padding-left: clamp(22px, 4vw, 34px);
}

.el-timeline :deep(.el-timeline-item__timestamp) {
  margin-bottom: 10px;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.04em;
  color: var(--el-text-color-secondary);
}

.el-card {
  position: relative;
  --el-card-padding: 0;
  background: transparent;
  border: 0;
  border-radius: 0;
  overflow-wrap: anywhere;
  cursor: pointer;
}

.el-card :deep(.el-card__body) {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  align-items: start;
  gap: 8px;
  padding-bottom: 20px;
}

.el-image {
  width: 100%;
  aspect-ratio: 5 / 2;
  border-radius: var(--surface-radius);
  background: var(--el-fill-color-light);
  margin-bottom: 6px;
}

@media (min-width: 640px) {
  .el-card :deep(.el-card__body:has(.el-image)) {
    grid-template-columns: minmax(0, 1fr) 148px;
    column-gap: 24px;
  }

  .el-image {
    grid-column: 2;
    grid-row: 1 / span 2;
    aspect-ratio: 3 / 2;
    margin: 0;
  }

  .el-card :is(.title, p) {
    grid-column: 1;
  }
}

.title::after {
  content: '';
  position: absolute;
  inset: 0;
  z-index: 1;
}

.el-card:focus-within {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.title {
  font-family: inherit;
  background: none;
  border: none;
  text-align: start;
  padding: 0;
  text-decoration: none;
  cursor: pointer;
  max-width: 100%;
  justify-self: start;
  min-width: 0;
  font-size: clamp(19px, 3vw, 22px);
  font-weight: 600;
  line-height: 1.45;
  color: var(--el-text-color-primary);
}

.el-card:is(:hover, :focus-within) .title {
  color: var(--el-color-primary);
}

.el-card :deep(:is(em, mark)) {
  background: var(--el-color-primary-light-9);
  color: var(--el-color-primary);
  font-style: normal;
  border-radius: 3px;
}

@media (hover: hover) and (prefers-reduced-motion: no-preference) {
  .el-image :deep(img) {
    transition: transform 200ms ease;
  }

  .el-card:hover .el-image :deep(img) {
    transform: scale(1.035);
  }
}

.el-card p {
  margin: 0;
  font-size: 16px;
  line-height: 1.75;
  color: var(--el-text-color-regular);
}
</style>
