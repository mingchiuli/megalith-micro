import type { TableInstance } from 'element-plus'
import type { ShallowRef } from 'vue'

export const displayState = (tableRef: Readonly<ShallowRef<TableInstance | null>>) => {
  const wide = ref(false)
  const compact = ref(false)
  const fix = computed<'right' | false>(() => (wide.value ? 'right' : false))
  const fixSelection = computed<'left' | false>(() => (wide.value ? 'left' : false))

  const resize = () => {
    const width = document.body.clientWidth
    compact.value = width <= 680
    const nextWide = width > 900
    if (wide.value === nextWide) return
    wide.value = nextWide
    void nextTick(() => tableRef.value?.doLayout())
  }

  onMounted(() => {
    resize()
    window.addEventListener('resize', resize)
  })
  onUnmounted(() => window.removeEventListener('resize', resize))

  return { fix, fixSelection, compact }
}
