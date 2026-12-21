import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { useDraftAutosave } from '../useDraftAutosave'
import type { EditForm } from '@/type/entity'

const setup = () => {
  const form = reactive<EditForm>({
    id: 1,
    userId: 2,
    collaborationEpoch: 'first',
    title: '',
    description: '',
    content: '',
    draftRevision: 1,
    status: 0,
    link: '',
    sensitiveContentList: []
  })
  const enabled = ref(true)
  const manual = ref(false)
  const save = vi
    .fn<(id: number, payload: EditForm) => Promise<{ draftRevision: number }>>()
    .mockResolvedValue({ draftRevision: 3 })
  let state!: ReturnType<typeof useDraftAutosave>
  const host = mount(
    defineComponent({
      setup() {
        state = useDraftAutosave(form, enabled, manual, save)
        state.reset()
        return () => null
      }
    })
  )
  return { form, enabled, manual, save, state, host }
}
const tick = async () => {
  await nextTick()
  await vi.advanceTimersByTimeAsync(5000)
}
describe('draft autosave', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true)
  })
  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
  })
  it('coalesces short pauses but flushes continuous typing after 20 seconds', async () => {
    const { form, save, host } = setup()
    for (let i = 0; i < 5; i++) {
      form.content += 'typing'
      await nextTick()
      expect(save).not.toHaveBeenCalled()
      await vi.advanceTimersByTimeAsync(4000)
    }
    expect(save).toHaveBeenCalledOnce()
    host.unmount()
  })
  it('serializes edits and only acknowledges the snapshot actually sent', async () => {
    const { form, state, save, host } = setup()
    const first = Promise.withResolvers<{ draftRevision: number }>()
    save.mockReturnValueOnce(first.promise)
    form.title = 'one'
    await tick()
    form.title = 'two'
    await tick()
    expect(state.status.value).toBe('saving')
    expect(save).toHaveBeenCalledOnce()
    first.resolve({ draftRevision: 2 })
    await vi.advanceTimersByTimeAsync(0)
    expect(state.status.value).toBe('unsaved')
    await tick()
    expect(save).toHaveBeenLastCalledWith(
      1,
      expect.objectContaining({ title: 'two', draftRevision: 2 })
    )
    expect(state.status.value).toBe('saved')
    host.unmount()
  })
  it('retains errors for an explicit retry and does not retry while unauthorized', async () => {
    const { form, state, save, enabled, host } = setup()
    save.mockRejectedValueOnce(new Error('connection lost'))
    form.content = 'draft'
    await tick()
    expect(state.status.value).toBe('saveFailed')
    enabled.value = false
    state.retry()
    await tick()
    expect(save).toHaveBeenCalledOnce()
    enabled.value = true
    state.retry()
    await tick()
    expect(save).toHaveBeenCalledTimes(2)
    expect(state.status.value).toBe('saved')
    host.unmount()
  })
  it('saves pending edits after reconnect and cancels on disposal', async () => {
    const { form, state, save, host } = setup()
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false)
    window.dispatchEvent(new Event('offline'))
    form.content = 'offline'
    await tick()
    expect(save).not.toHaveBeenCalled()
    expect(state.status.value).toBe('offlineDraft')
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true)
    window.dispatchEvent(new Event('online'))
    await tick()
    expect(save).toHaveBeenCalledOnce()
    form.title = 'later'
    await nextTick()
    host.unmount()
    await tick()
    expect(save).toHaveBeenCalledOnce()
  })
  it('ignores old epoch responses and pauses during manual saves', async () => {
    const { form, state, save, manual, host } = setup()
    const first = Promise.withResolvers<{ draftRevision: number }>()
    save.mockReturnValueOnce(first.promise)
    form.title = 'old'
    await tick()
    form.collaborationEpoch = 'second'
    state.reset()
    first.resolve({ draftRevision: 8 })
    manual.value = true
    await state.beforeManualSave()
    form.title = 'new'
    await tick()
    expect(form.draftRevision).toBe(1)
    expect(save).toHaveBeenCalledOnce()
    state.acknowledge(state.snapshot.value)
    manual.value = false
    await tick()
    expect(save).toHaveBeenCalledOnce()
    host.unmount()
  })
})
