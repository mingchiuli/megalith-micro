import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useHttp } from '@/http/http'

export const useTableDelete = (endpoint: string, refresh: () => Promise<unknown>) => {
  const { POST } = useHttp()
  const { t } = useI18n()
  const selectedIds = ref<number[]>([])
  const deleting = ref(false)

  const selectRows = (rows: { id: number }[]) => {
    selectedIds.value = rows.map((row) => row.id)
  }

  const remove = async (target: number | 'selected') => {
    const batch = target === 'selected'
    const ids = batch ? selectedIds.value : [target]
    if (deleting.value || !ids.length) return
    deleting.value = true
    try {
      await POST<null>(endpoint, ids)
      selectedIds.value = []
      ElNotification({
        title: t('common.operationSuccess'),
        message: t(batch ? 'common.batchDeleteSuccess' : 'common.deleteSuccess'),
        type: 'success'
      })
      await refresh()
    } finally {
      deleting.value = false
    }
  }

  return { selectedIds, selectRows, deleting, remove }
}
