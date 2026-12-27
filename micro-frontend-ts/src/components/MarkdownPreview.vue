<script setup lang="ts">
import { MdPreview } from 'md-editor-v3'
import { previewFeatures } from '@/utils/markdown'
import { sanitizeHtml } from '@/utils/sanitize'
import { themeStore } from '@/stores'
import { logger } from '@/utils/logger'

const props = defineProps<{ content: string; id?: string; lineNumbers?: boolean }>()
const highlightFailed = ref(false)
const highlighted = defineAsyncComponent(async () => {
  try {
    await import('@/utils/highlight')
  } catch (error) {
    // Keep code readable without falling back to the editor's CDN.
    highlightFailed.value = true
    logger.warn('Syntax highlighting unavailable:', error)
  }
  return MdPreview
})
const theme = themeStore()
const features = computed(() => previewFeatures(props.content))
// MdPreview installs plugins at setup, not when a feature prop changes.
const featureKey = computed(() => JSON.stringify(features.value))
const localId = useId()
</script>

<template>
  <component
    :is="features.noHighlight ? MdPreview : highlighted"
    :id="id ?? `preview-${localId}`"
    :key="featureKey"
    :model-value="content"
    :show-code-row-number="lineNumbers"
    :theme="theme.isDark ? 'dark' : 'light'"
    :sanitize="sanitizeHtml"
    v-bind="features"
    :no-highlight="features.noHighlight || highlightFailed"
  />
</template>

<style>
.md-editor-echarts {
  width: 100%;
  aspect-ratio: 16 / 9;
}
</style>
