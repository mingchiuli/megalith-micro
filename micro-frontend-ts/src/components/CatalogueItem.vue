<script lang="ts" setup>
import type { CatalogueLabel } from '@/type/entity'
import type { ElTree } from 'element-plus'
import { useI18n } from 'vue-i18n'

const { t } = useI18n()
const expanded = ref(false)
defineProps<{
  width: number
}>()

const loadingCatalogue = defineModel<boolean>('loadingCatalogue')
const loading = ref(true)
const data = ref<CatalogueLabel[]>()
const defaultProps = { children: 'children', label: 'label' }
const rollGap = 10
const treeRef = useTemplateRef<InstanceType<typeof ElTree>>('tree')
let headings: HTMLElement[] = []
let frame = 0
let observer: ResizeObserver | undefined
let current = -1
let disposed = false

// Heading order stays stable when images load or code blocks expand. Read live
// positions only along the binary-search path, not for the entire tree.
const syncSection = () => {
  frame = 0
  let low = 0
  let high = headings.length
  while (low < high) {
    const mid = Math.floor((low + high) / 2)
    if (headings[mid]!.getBoundingClientRect().top <= rollGap + 1) low = mid + 1
    else high = mid
  }
  const index = low - 1
  if (index === current || disposed) return
  current = index
  treeRef.value?.setCurrentKey(index < 0 ? null : String(index))
  const url = new URL(location.href)
  url.hash = index < 0 ? '' : String(index)
  history.replaceState({ ...history.state, current: url.pathname + url.search + url.hash }, '', url)
}

const scheduleSync = () => {
  if (!disposed && !frame) frame = requestAnimationFrame(syncSection)
}

const jump = (index: number) => {
  const heading = headings[index]
  if (!heading) return
  window.scrollBy({ top: heading.getBoundingClientRect().top - rollGap, behavior: 'instant' })
  scheduleSync()
}

const handleNodeClick = async (node: CatalogueLabel) => {
  expanded.value = false
  await nextTick()
  jump(Number(node.id))
}

const render = async () => {
  const preview = document.getElementById('preview-only-preview')
  if (!preview || disposed) return
  headings = Array.from(preview.querySelectorAll<HTMLElement>('h1,h2,h3,h4,h5,h6'))
  if (!headings.length) {
    loadingCatalogue.value = false
    return
  }
  const roots: CatalogueLabel[] = []
  const stack: { level: number; node: CatalogueLabel }[] = []
  headings.forEach((heading, index) => {
    const level = Number(heading.tagName[1])
    while (stack.length && stack.at(-1)!.level >= level) stack.pop()
    const node: CatalogueLabel = { id: String(index), label: heading.innerText, children: [] }
    const siblings = stack.at(-1)?.node.children ?? roots
    siblings.push(node)
    stack.push({ level, node })
  })
  data.value = roots
  loading.value = false
  await nextTick()
  if (disposed) return
  if (/^#\d+$/.test(location.hash)) jump(Number(location.hash.slice(1)))
  window.addEventListener('scroll', scheduleSync, { passive: true })
  window.addEventListener('resize', scheduleSync)
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(scheduleSync)
    observer.observe(preview)
  }
}

onBeforeUnmount(() => {
  disposed = true
  window.removeEventListener('scroll', scheduleSync)
  window.removeEventListener('resize', scheduleSync)
  observer?.disconnect()
  cancelAnimationFrame(frame)
})

defineExpose({
  render
})
</script>

<template>
  <button
    v-if="!loading"
    class="catalogue-toggle"
    type="button"
    :aria-expanded="expanded"
    @click="expanded = !expanded"
  >
    {{ t('blog.catalogue') }}
  </button>
  <el-card shadow="never" class="box" :class="{ expanded }">
    <el-skeleton animated :loading="loading" :throttle="100">
      <template #template>
        <el-skeleton :rows="2" animated />
      </template>
      <template #default>
        <el-tree
          :data="data"
          :props="defaultProps"
          :indent="12"
          accordion
          @node-click="handleNodeClick"
          ref="tree"
          node-key="id"
          highlight-current
        />
      </template>
    </el-skeleton>
  </el-card>
</template>

<style scoped>
.catalogue-toggle {
  display: none;
}

@media (max-width: calc(45rem + 479.99px)) {
  .catalogue-toggle {
    display: block;
    padding: 10px 14px;
    border: none;
    border-radius: var(--el-border-radius-base);
    background: var(--el-color-primary-light-9);
    color: var(--el-color-primary);
    cursor: pointer;
  }
  .box:not(.expanded) {
    display: none;
  }
  .box.expanded {
    width: 100%;
    max-height: 45dvh;
    overflow-y: auto;
    margin-block: 10px;
  }
}

.box {
  border: 0;
  border-left: 1px solid var(--el-border-color-light);
  border-radius: 0;
  background: transparent;
  width: v-bind(width + 'px');
  box-sizing: border-box;
}

.el-card:deep(.el-card__body) {
  padding: 0 0 0 12px;
}

.box :deep(.el-tree-node__content) {
  height: auto;
  min-height: 34px;
  color: var(--el-text-color-secondary);
  border-radius: var(--el-border-radius-small);
}

.box :deep(.el-tree-node__label) {
  white-space: normal;
  overflow-wrap: anywhere;
  line-height: 1.5;
  padding: 6px 6px 6px 0;
}

.box :deep(.is-current > .el-tree-node__content) {
  box-shadow: inset 2px 0 var(--el-color-primary);
  font-weight: 600;
  color: var(--el-color-primary);
}
</style>
