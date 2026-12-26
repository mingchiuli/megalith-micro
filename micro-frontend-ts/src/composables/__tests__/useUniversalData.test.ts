import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useUniversalData } from '@/composables/useUniversalData'
import { ssrDataStore } from '@/stores'

describe('useUniversalData', () => {
  beforeEach(() => setActivePinia(createPinia()))

  it('consumes hydrated data without issuing another browser request', () => {
    ssrDataStore().set('page', { title: 'hydrated' })
    const loader = vi.fn()
    const apply = vi.fn()
    const component = defineComponent({
      setup() {
        useUniversalData('page', loader, apply)
        return () => null
      }
    })

    const wrapper = mount(component)

    expect(apply).toHaveBeenCalledWith({ title: 'hydrated' })
    expect(loader).not.toHaveBeenCalled()
    expect(ssrDataStore().has('page')).toBe(false)
    wrapper.unmount()
  })

  it('loads on mount and refreshes without retaining SPA cache data', async () => {
    const loader = vi
      .fn()
      .mockResolvedValueOnce({ title: 'first' })
      .mockResolvedValueOnce({ title: 'second' })
    const apply = vi.fn()
    let refresh!: () => Promise<{ title: string }>
    const component = defineComponent({
      setup() {
        const universalData = useUniversalData('page', loader, apply)
        refresh = universalData.refresh
        return () => null
      }
    })
    const wrapper = mount(component)
    await flushPromises()

    expect(apply).toHaveBeenLastCalledWith({ title: 'first' })
    await refresh()
    expect(apply).toHaveBeenLastCalledWith({ title: 'second' })
    expect(ssrDataStore().has('page')).toBe(false)
    wrapper.unmount()
  })

  it('ignores a late first page without releasing the next page’s loading state', async () => {
    const initial = Promise.withResolvers<string>()
    const next = Promise.withResolvers<string>()
    const apply = vi.fn()
    const loading = ref(true)
    let refresh!: () => Promise<string>
    const wrapper = mount(
      defineComponent({
        setup() {
          const load = vi
            .fn()
            .mockReturnValueOnce(initial.promise)
            .mockReturnValueOnce(next.promise)
          refresh = useUniversalData('page', load, apply, { loading }).refresh
          return () => null
        }
      })
    )
    const pending = refresh()
    initial.resolve('old')
    await flushPromises()
    expect(apply).not.toHaveBeenCalled()
    expect(loading.value).toBe(true)
    next.resolve('new')
    await pending
    expect(apply).toHaveBeenCalledExactlyOnceWith('new')
    expect(loading.value).toBe(false)
    wrapper.unmount()
  })

  it('ignores stale errors and does not apply pending data after unmount', async () => {
    const initial = Promise.withResolvers<string>()
    const next = Promise.withResolvers<string>()
    const apply = vi.fn()
    let state!: ReturnType<typeof useUniversalData<string>>
    const wrapper = mount(
      defineComponent({
        setup() {
          const load = vi
            .fn()
            .mockReturnValueOnce(initial.promise)
            .mockReturnValueOnce(next.promise)
          state = useUniversalData<string>('page', load, apply)
          return () => null
        }
      })
    )
    const pending = state.refresh()
    initial.reject(new Error('late'))
    await flushPromises()
    expect(state.error.value).toBeUndefined()
    wrapper.unmount()
    next.resolve('gone')
    await pending
    expect(apply).not.toHaveBeenCalled()
  })

  it('records initial loading failures and always releases loading state', async () => {
    const failure = new Error('request failed')
    const loader = vi.fn().mockRejectedValue(failure)
    const loading = ref(true)
    let error!: Readonly<Ref<unknown>>
    let refresh!: () => Promise<unknown>
    const component = defineComponent({
      setup() {
        const universalData = useUniversalData('page', loader, vi.fn(), { loading })
        error = universalData.error
        refresh = universalData.refresh
        return () => null
      }
    })

    const wrapper = mount(component)
    await flushPromises()

    expect(loading.value).toBe(false)
    expect(error.value).toBe(failure)
    await expect(refresh()).rejects.toBe(failure)
    expect(loading.value).toBe(false)
    wrapper.unmount()
  })
})
