<script lang="ts" setup>
import { isAxiosError } from 'axios'
import { useHttp } from '@/http/http'
import type { BlogExhibit } from '@/type/entity'
import Catalogue from '@/components/CatalogueItem.vue'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/preview.css'
import { blogsStore, protectedBlogStore, themeStore } from '@/stores'
import { sanitizeHtml } from '@/utils/sanitize'
import { useUniversalData } from '@/composables'
import { useHead } from '@unhead/vue'

const route = useRoute()
const { GET } = useHttp()
const blogId = route.params.id as string
const historyFeed = blogsStore()
const loading = ref(true)
const denied = ref(false)
const loadingCatalogue = ref(true)

// 主题管理
const theme = themeStore()
const { isDark } = storeToRefs(theme)
const editorTheme = computed(() => (isDark.value ? 'dark' : 'light'))

const blog = reactive<BlogExhibit>({
  title: '',
  description: '',
  content: '',
  avatar: '',
  readCount: 0,
  nickname: '',
  created: ''
})

const catalogueRef = useTemplateRef<InstanceType<typeof Catalogue>>('catalogue')

const previewReady = ref(false)
const renderCatalogue = async (html: string) => {
  if (html && !previewReady.value) {
    previewReady.value = true
    loading.value = false
    await nextTick()
    await catalogueRef.value?.render()
    if (!protectedBlog && !location.hash && window.matchMedia('(max-width: 680px)').matches) {
      const top = historyFeed.readingPosition(blogId)
      if (top) window.scrollTo({ top, behavior: 'instant' })
    }
  }
}

onMounted(() => theme.initTheme())

const fetchBlog = async () => {
  try {
    return await GET<BlogExhibit>(API_ENDPOINTS.BLOG_PUBLIC.GET_BLOG_INFO(blogId))
  } catch (error) {
    // Hydrate a definitive denial, never the Axios error (which can contain cookies).
    if (
      isAxiosError(error) &&
      (error.response?.status === 403 ||
        (error.response?.status === 401 && error.response.data?.code === 10))
    )
      return null
    throw error
  }
}

const applyBlog = (data: BlogExhibit | null) => {
  if (!data) {
    denied.value = true
    loading.value = false
    return
  }
  blog.title = data.title
  blog.description = data.description
  blog.avatar = data.avatar
  blog.readCount = data.readCount
  blog.nickname = data.nickname
  blog.created = data.created
  blog.content = '>' + data.description + '\n\n' + data.content
}

const protectedBlog = protectedBlogStore().take(blogId)
if (protectedBlog) {
  applyBlog(protectedBlog)
  loading.value = false
} else useUniversalData(`blog:${blogId}`, fetchBlog, applyBlog, { loading })
onBeforeUnmount(() => {
  if (!protectedBlog && blog.content && window.matchMedia('(max-width: 680px)').matches) {
    historyFeed.rememberReading(blogId, window.scrollY)
  }
})

useHead(() => ({
  title: blog.title || undefined,
  meta: blog.description
    ? [
        { name: 'description', content: blog.description },
        { property: 'og:title', content: blog.title },
        { property: 'og:description', content: blog.description }
      ]
    : []
}))
</script>

<template>
  <div v-if="denied" class="front" role="alert">
    <p>{{ $t('blog.accessDenied') }}</p>
    <router-link to="/blogs">{{ $t('common.back') }}</router-link>
  </div>
  <div v-else class="front">
    <div class="exhibit-title">{{ blog.title }}</div>
    <div class="byline">
      <el-avatar class="exhibit-avatar" :src="blog.avatar" />
      <el-text class="exhibit-author" size="large">{{
        $t('blog.author', { name: blog.nickname })
      }}</el-text>
      <el-text class="exhibit-time" size="default">{{ blog.created }}</el-text>
      <el-text class="exhibit-read-count" size="default">{{
        $t('blog.readCount', { count: blog.readCount })
      }}</el-text>
    </div>
    <div class="affix">
      <CatalogueItem
        v-if="loadingCatalogue"
        ref="catalogue"
        v-model:loading-catalogue="loadingCatalogue"
        :width="200"
      />
    </div>
    <el-skeleton animated :loading="loading" :throttle="300">
      <template #template>
        <el-skeleton :rows="15" />
      </template>
    </el-skeleton>
    <el-card shadow="never" class="content" v-show="!loading">
      <md-preview
        id="preview-only"
        v-model="blog.content"
        :showCodeRowNumber="true"
        :theme="editorTheme"
        :sanitize="sanitizeHtml"
        @on-html-changed="renderCatalogue"
      />
    </el-card>
    <DiscussItem v-if="previewReady" />
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.exhibit-title {
  font-size: clamp(27px, 4vw, 36px);
  line-height: 1.35;
  font-weight: 650;
  overflow-wrap: anywhere;
  text-wrap: balance;
  letter-spacing: -0.02em;
}

.byline {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px 14px;
  margin: 18px 0 12px;
  padding-bottom: 22px;
  border-bottom: 1px solid var(--el-border-color-light);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.exhibit-time,
.exhibit-read-count {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

.exhibit-avatar {
  --el-avatar-size: 32px;
}

.el-card.content {
  --el-card-padding: 0;
  background: transparent;
  border: none;
}

#preview-only {
  --md-bk-color: var(--el-bg-color);
  --md-color: var(--el-text-color-regular);
}

#preview-only :deep(.md-editor-preview) {
  --md-theme-bg-color: var(--el-bg-color);
  --md-theme-bg-color-inset: var(--el-fill-color-light);
  --md-theme-border-color: var(--el-border-color);
  --md-theme-table-stripe-color: var(--el-fill-color-lighter);
  --md-theme-color-hover: var(--el-fill-color);
  font-family: var(--el-font-family);
  font-size: clamp(16px, 2vw, 18px);
  line-height: 1.8;
  word-break: normal;
  overflow-wrap: anywhere;
}

#preview-only :deep(:is(h1, h2, h3, h4, h5, h6, th)) {
  color: var(--el-text-color-primary);
}

#preview-only :deep(p) {
  line-height: 1.85;
}

#preview-only :deep(a) {
  display: inline;
  line-height: inherit;
  color: var(--el-color-primary);
  text-underline-offset: 3px;
}

#preview-only :deep(blockquote) {
  padding: 12px 18px;
  border-left: 3px solid var(--el-color-primary);
  border-radius: 0 var(--el-border-radius-base) var(--el-border-radius-base) 0;
  background: var(--el-color-primary-light-9);
  color: var(--el-text-color-regular);
}

#preview-only :deep(:not(pre) > code) {
  background: var(--el-fill-color);
  color: var(--el-text-color-primary);
  padding: 2px 5px;
  border-radius: 5px;
}

#preview-only :deep(.md-editor-code) {
  border-radius: var(--el-border-radius-base);
  overflow: hidden;
}

#preview-only :deep(img:not(.medium-zoom-image--opened)) {
  max-width: 100%;
  height: auto;
}

#preview-only :deep(table) {
  display: block;
  overflow-x: auto;
  max-width: 100%;
  font-size: 0.92em;
}

#preview-only :deep(:is(th, td)) {
  min-width: 6rem;
  padding: 10px 14px;
  border-color: var(--el-border-color-light);
}

#preview-only :deep(th) {
  background-color: var(--el-fill-color-light);
}

@media (max-width: 480px) {
  #preview-only :deep(:is(th, td)) {
    padding: 8px;
  }
}

.affix:empty {
  display: none;
}

/* Keep the 200px catalogue outside the centered reading column. */
@media (min-width: calc(45rem + 480px)) {
  .affix {
    display: block;
    position: fixed;
    top: min(56px, 8dvh);
    left: calc(50% + 22.5rem + 20px);
    max-height: calc(100dvh - min(112px, 16dvh));
    overflow-y: auto;
    overscroll-behavior: contain;
  }
}
</style>
