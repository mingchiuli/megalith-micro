<script lang="ts" setup>
import type {
  BlogDesc,
  BlogRecommendation,
  PageAdapter,
  RecommendationFeed,
  SearchPage
} from '@/type/entity'
import { useHttp } from '@/http/http'
import { loginStateStore, tabStore, blogsStore, menuStore, themeStore } from '@/stores'
import Search from '@/components/SearchItem.vue'
import InfiniteScrollFooter from '@/components/InfiniteScrollFooter.vue'
import { Status } from '@/type/entity'
import { buildCommonUrls } from '@/config/apiConfig'
import { Moon, Sunny } from '@element-plus/icons-vue'
import { sanitizeHighlight } from '@/utils/sanitize'
import { useUniversalData } from '@/composables'

type FeedPayload =
  | { kind: 'recommendations'; feed: RecommendationFeed }
  | { kind: 'search'; page: SearchPage<BlogDesc> }

const IMAGE_LOAD_TIMEOUT_MS = 10_000
const requestLoading = ref(true)
const loadingMore = ref(false)
const imageLoading = ref(false)
const feedError = ref(false)
const { GET } = useHttp()
const router = useRouter()
const route = useRoute()
const searchDialogVisible = ref(false)
const searchRef = useTemplateRef<InstanceType<typeof Search>>('searchRef')
const readTokenDialogVisible = ref(false)
const blogId = ref(0)
const recommendations = ref<BlogRecommendation[]>([])
const searchPage: PageAdapter<BlogDesc> = reactive({
  content: [],
  totalElements: 0,
  pageSize: 5,
  pageNumber: 1
})
const recommendationHasMore = ref(false)
const recommendationCursor = ref<string>()
const searchHasMore = ref(false)
let feedGeneration = 0

const { searchPageNum, keywords } = storeToRefs(blogsStore())
searchPageNum.value = 1
keywords.value = typeof route.query.q === 'string' ? route.query.q : ''

const { login } = storeToRefs(loginStateStore())
const theme = themeStore()
const { isDark } = storeToRefs(theme)

// 推荐项与筛选结果共用同一套文章卡片样式
const feedCards = computed<BlogDesc[]>(() =>
  keywords.value
    ? searchPage.content
    : recommendations.value.map((item) => ({ ...item, status: Status.NORMAL }))
)
const hasContent = computed(() => feedCards.value.length > 0)
const hasMore = computed(() => (keywords.value ? searchHasMore.value : recommendationHasMore.value))
const paginationLoading = computed(
  () => loadingMore.value || (requestLoading.value && hasContent.value)
)
const skeletonLoading = computed(
  () => imageLoading.value || (requestLoading.value && !hasContent.value)
)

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

let pendingImageIds = new Set<number>()
let imageLoadTimeout: ReturnType<typeof globalThis.setTimeout> | undefined

const clearImageLoadTimeout = () => {
  if (imageLoadTimeout === undefined) return
  globalThis.clearTimeout(imageLoadTimeout)
  imageLoadTimeout = undefined
}

const finishImageBatch = () => {
  clearImageLoadTimeout()
  pendingImageIds.clear()
  imageLoading.value = false
}

const startImageBatch = (items: BlogDesc[]) => {
  clearImageLoadTimeout()
  pendingImageIds = new Set(items.filter((item) => item.link).map((item) => item.id))
  imageLoading.value = pendingImageIds.size > 0
  if (import.meta.env.SSR || !imageLoading.value) return
  imageLoadTimeout = globalThis.setTimeout(finishImageBatch, IMAGE_LOAD_TIMEOUT_MS)
}

const settleImage = (id: number) => {
  if (!pendingImageIds.delete(id) || pendingImageIds.size) return
  finishImageBatch()
}

onUnmounted(() => {
  clearImageLoadTimeout()
  window.removeEventListener('keydown', openSearchShortcut)
})

const appendUnique = <T extends { id: number }>(current: T[], incoming: T[]) => {
  const ids = new Set(current.map((item) => item.id))
  return [...current, ...incoming.filter((item) => !ids.has(item.id))]
}

const applySearchPage = (data: PageAdapter<BlogDesc>) => {
  const reset = data.pageNumber <= 1
  searchPage.content = reset ? data.content : appendUnique(searchPage.content, data.content)
  searchPage.totalElements = data.totalElements
  searchPage.pageSize = data.pageSize
  searchPage.pageNumber = data.pageNumber
  searchPageNum.value = data.pageNumber
  searchHasMore.value = data.last === undefined ? data.content.length >= data.pageSize : !data.last
  feedError.value = false
  if (reset) startImageBatch(data.content)
}

const applyRecommendationFeed = (feed: RecommendationFeed) => {
  const reset = feed.restart || !recommendationCursor.value
  recommendations.value = reset ? feed.content : appendUnique(recommendations.value, feed.content)
  recommendationCursor.value = feed.nextCursor
  recommendationHasMore.value = feed.hasMore
  feedError.value = false
}

const applyFeedPayload = (payload: FeedPayload) => {
  if (payload.kind === 'search') applySearchPage(payload.page)
  else applyRecommendationFeed(payload.feed)
}

const loadActiveFeed = async (): Promise<FeedPayload> => {
  feedError.value = false
  try {
    if (keywords.value) {
      return {
        kind: 'search',
        page: await GET<SearchPage<BlogDesc>>(
          buildCommonUrls.searchQuery({
            keywords: keywords.value,
            currentPage: 1,
            allInfo: true
          })
        )
      }
    }
    return {
      kind: 'recommendations',
      feed: await GET<RecommendationFeed>(buildCommonUrls.recommendationFeed())
    }
  } catch (cause) {
    feedError.value = true
    throw cause
  }
}

const initialKey = keywords.value
  ? `blog-feed:search:${keywords.value}:1`
  : 'blog-feed:recommendations:1'
const { refresh: refreshFeed } = useUniversalData<FeedPayload>(
  initialKey,
  loadActiveFeed,
  applyFeedPayload,
  { loading: requestLoading }
)

const fillSearchData = (payload: PageAdapter<BlogDesc>) => {
  if (!keywords.value) return
  if (payload.pageNumber <= 1) feedGeneration += 1
  applySearchPage(payload)
}

const loadRecommendationFeed = async () => {
  const generation = feedGeneration
  const cursor = recommendationCursor.value
  if (!cursor) {
    recommendationHasMore.value = false
    return
  }
  loadingMore.value = true
  feedError.value = false
  try {
    const feed = await GET<RecommendationFeed>(buildCommonUrls.recommendationFeed(cursor))
    if (generation !== feedGeneration || keywords.value) return
    applyRecommendationFeed(feed)
  } catch {
    if (generation === feedGeneration && !keywords.value) feedError.value = true
  } finally {
    loadingMore.value = false
  }
}

const loadMore = async () => {
  if (paginationLoading.value || feedError.value || !hasMore.value) return
  if (!keywords.value) {
    await loadRecommendationFeed()
    return
  }

  loadingMore.value = true
  try {
    await nextTick()
    await searchRef.value?.searchAllInfo(keywords.value, searchPageNum.value + 1)
  } finally {
    loadingMore.value = false
  }
}

const retryFeed = () => {
  feedError.value = false
  if (hasContent.value) {
    void loadMore()
    return
  }
  imageLoading.value = false
  void refreshFeed().catch(() => undefined)
}

const highlighted = (label: string, html: string) => sanitizeHighlight(label + html)

const to = (id: number, status: Status) => {
  if (status === Status.NORMAL || status === Status.SENSITIVE_FILTER) {
    void router.push({ name: 'blog', params: { id } })
  } else {
    readTokenDialogVisible.value = true
    blogId.value = id
  }
}

const clearSearch = () => {
  searchRef.value?.cancelSearch()
  feedGeneration += 1
  keywords.value = ''
  searchPageNum.value = 1
  searchPage.content = []
  searchPage.totalElements = 0
  recommendations.value = []
  recommendationCursor.value = undefined
  recommendationHasMore.value = false
  loadingMore.value = false
  feedError.value = false
  finishImageBatch()
  void refreshFeed().catch(() => undefined)
}

const goToBack = () => {
  void router.push({
    name: tabStore().editableTabsValue ? tabStore().editableTabsValue : menuStore().menuTree!.name
  })
}
</script>

<template>
  <div class="front">
    <ReadTokenItem v-model:read-token-dialog-visible="readTokenDialogVisible" :blog-id="blogId" />
    <div class="feed-toolbar">
      <el-link
        type="success"
        size="large"
        class="door"
        v-if="login && menuStore().menuTree"
        @click="goToBack"
        >{{ $t('blog.enterAdmin') }}</el-link
      >
      <el-link class="door" type="warning" v-if="keywords" link @click="clearSearch">{{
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
          ref="searchRef"
          @trans-search-data="fillSearchData"
          @search-error="feedError = true"
          v-model:loading="requestLoading"
          v-model:search-dialog-visible="searchDialogVisible"
        />
      </div>
    </div>

    <section class="description">
      <el-skeleton class="blogs-skeleton" animated :loading="skeletonLoading">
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
            v-for="blog in feedCards"
            :key="blog.id"
            :timestamp="blog.created"
            placement="top"
            type="primary"
            v-show="!skeletonLoading"
          >
            <el-card shadow="never" @click="to(blog.id, blog.status)">
              <el-image
                v-if="blog.link"
                :key="blog.link"
                :src="blog.link"
                fit="cover"
                @load="settleImage(blog.id)"
                @error="settleImage(blog.id)"
              ></el-image>
              <p v-if="blog.score">
                {{ $t('blog.searchScore', { score: blog.score }) }}
              </p>
              <el-link class="title" underline="never">{{ blog.title }}</el-link>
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
      <p v-if="!skeletonLoading && !hasContent && !feedError" class="feed-empty">
        {{ keywords ? $t('blog.noSearchResults') : $t('blog.noRecommendations') }}
      </p>
    </section>

    <InfiniteScrollFooter
      v-if="(hasContent || feedError) && !skeletonLoading"
      :loading="paginationLoading"
      :has-more="hasMore"
      :error="feedError"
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

.title {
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
