<script lang="ts" setup>
import { useHttp } from '@/http/http'

const MarkdownPreview = defineAsyncComponent(() => import('@/components/MarkdownPreview.vue'))

const props = withDefaults(
  defineProps<{
    text: string
    maxLength: number
    markdown?: boolean
    bodyUrl?: string
  }>(),
  { markdown: false }
)

const { GET } = useHttp()
const preview = computed(() => {
  let count = 0
  let length = 0
  for (const char of props.text) {
    if (count++ === props.maxLength) return `${props.text.slice(0, length)}...`
    length += char.length
  }
  return props.text
})
// The row key includes the article, projection revision and draft/publication selection.
const body = shallowRef<string>()
const pending = ref(false)
const failed = ref(false)
const opened = ref(false)
const controller = new AbortController()
const load = async () => {
  opened.value = true
  if (!props.bodyUrl || pending.value || body.value !== undefined) return
  pending.value = true
  failed.value = false
  try {
    body.value = await GET<string>(props.bodyUrl, { signal: controller.signal })
  } catch {
    failed.value = true
  } finally {
    pending.value = false
  }
}
onBeforeUnmount(() => controller.abort())
</script>

<template>
  <el-popover
    effect="light"
    trigger="hover"
    @show="load"
    :placement="markdown ? 'bottom' : 'top'"
    :width="markdown ? 'min(500px, calc(100vw - 32px))' : 200"
    :show-after="markdown ? 1000 : 0"
    :popper-style="markdown ? 'max-height: min(300px, 60dvh); overflow: auto' : undefined"
  >
    <template #default>
      <span v-if="failed">{{ $t('admin.previewUnavailable') }}</span>
      <span v-else-if="pending">{{ preview }} …</span>
      <MarkdownPreview v-else-if="markdown && opened" :content="body ?? text" />
      <span v-else>{{ text }}</span>
    </template>
    <template #reference
      ><span>{{ preview }}</span></template
    >
  </el-popover>
</template>
