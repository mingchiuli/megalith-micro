import { computed, onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import type { EditForm } from '@/type/entity'
import { logger } from '@/utils/logger'

export const draftPayload = (form: EditForm) => ({
  ...form,
  sensitiveContentList: form.sensitiveContentList.map((span) => ({ ...span }))
})

export const useDraftAutosave = (
  form: EditForm,
  enabled: Ref<boolean>,
  manual: Ref<boolean>,
  save: (id: number, payload: EditForm) => Promise<{ draftRevision: number }>
) => {
  const snapshot = computed(() =>
    JSON.stringify([
      form.title,
      form.description,
      form.content,
      form.status,
      form.link,
      form.sensitiveContentList
    ])
  )
  const acknowledged = ref<string>()
  const dirty = computed(
    () => acknowledged.value !== undefined && snapshot.value !== acknowledged.value
  )
  const offline = ref(false)
  const saving = ref(false)
  const failed = ref(false)
  const canSave = computed(
    () => enabled.value && !manual.value && !offline.value && !!form.id && !!form.collaborationEpoch
  )
  let firstEditAt: number | undefined
  let pending: Promise<void> | undefined
  let timer: ReturnType<typeof setTimeout> | undefined
  let generation = 0

  const cancelTimer = () => {
    if (timer !== undefined) globalThis.clearTimeout(timer)
    timer = undefined
  }
  const reset = () => {
    generation++
    firstEditAt = undefined
    cancelTimer()
    pending = undefined
    saving.value = false
    failed.value = false
    acknowledged.value = snapshot.value
  }
  const acknowledge = (sent: string) => {
    if (sent === snapshot.value) firstEditAt = undefined
    acknowledged.value = sent
    failed.value = false
  }
  const schedule = () => {
    cancelTimer()
    if (!dirty.value) {
      firstEditAt = undefined
      return
    }
    firstEditAt ??= Date.now()
    if (canSave.value && !pending && !failed.value) {
      const remaining = Math.max(0, firstEditAt + 20_000 - Date.now())
      timer = globalThis.setTimeout(flush, Math.min(5000, remaining))
    }
  }
  const flush = () => {
    cancelTimer()
    if (!canSave.value || (!dirty.value && !failed.value) || pending) return
    firstEditAt = undefined
    const sent = snapshot.value
    const owner = generation
    saving.value = true
    failed.value = false
    pending = save(form.id!, draftPayload(form))
      .then((draft) => {
        if (owner !== generation) return
        form.draftRevision = draft.draftRevision
        form.hasDraft = true
        acknowledge(sent)
      })
      .catch((error) => {
        if (owner !== generation) return
        failed.value = true
        logger.warn('Failed to autosave the server draft:', error)
      })
      .finally(() => {
        if (owner !== generation) return
        pending = undefined
        saving.value = false
        // New changes must use the revision acknowledged by the previous request.
        schedule()
      })
  }
  const beforeManualSave = async () => {
    cancelTimer()
    await pending
  }
  const updateNetwork = () => {
    offline.value = !navigator.onLine
  }
  watch([snapshot, canSave], schedule)
  onMounted(() => {
    updateNetwork()
    window.addEventListener('online', updateNetwork)
    window.addEventListener('offline', updateNetwork)
  })
  onBeforeUnmount(() => {
    generation++
    cancelTimer()
    window.removeEventListener('online', updateNetwork)
    window.removeEventListener('offline', updateNetwork)
  })
  const status = computed(() => {
    if (offline.value) return 'offlineDraft'
    if (manual.value || saving.value) return 'saving'
    if (failed.value) return 'saveFailed'
    return dirty.value ? 'unsaved' : 'saved'
  })
  return { status, dirty, snapshot, reset, acknowledge, beforeManualSave, retry: flush, canSave }
}
