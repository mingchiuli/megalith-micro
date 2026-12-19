import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const mocks = vi.hoisted(() => ({ GET: vi.fn(), routerPush: vi.fn() }))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET })
}))

vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRouter: () => ({ push: mocks.routerPush })
}))

import SearchItem from '@/components/SearchItem.vue'
import type { SearchPage, BlogDesc } from '@/type/entity'
import { blogsStore } from '@/stores'

const buildPage = (content: BlogDesc[]): SearchPage<BlogDesc> => ({
  content,
  pageSize: 10,
  totalElements: content.length,
  pageNumber: 1,
  additional: null
})

const mountSearch = () =>
  mount(SearchItem, {
    attachTo: document.body,
    props: {
      loading: false,
      searchDialogVisible: true
    },
    global: {
      plugins: [ElementPlus]
    }
  })

describe('SearchItem.vue', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  afterEach(() => {
    vi.useRealTimers()
    document.body.innerHTML = ''
  })

  const article: BlogDesc = {
    id: 9,
    title: 'Vue',
    description: '',
    link: '',
    created: '',
    status: 0,
    highlight: {
      title: ['<em>Vue</em><script>x</script>'],
      description: ['summary'],
      content: ['body']
    }
  }

  const open = async () => {
    const wrapper = mountSearch()
    await flushPromises()
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const field = new DOMWrapper(document.querySelector('input')!)
    const form = new DOMWrapper(document.querySelector('form')!)
    return { wrapper, field, form }
  }

  it('opens the search dialog without requesting suggestions or rankings', async () => {
    const { wrapper, field } = await open()
    expect(document.body.textContent).not.toContain('本周阅读排行')
    expect(field.attributes('role')).toBe('combobox')
    expect(field.attributes('aria-expanded')).toBe('false')
    expect(document.querySelector('button[type=submit]:disabled')).not.toBeNull()
    expect(mocks.GET).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('ignores a blank submission without clearing the feed', async () => {
    blogsStore().keywords = 'original'
    const { wrapper, field, form } = await open()
    await field.setValue('   ')
    await form.trigger('submit')
    expect(blogsStore().keywords).toBe('original')
    expect(mocks.GET).not.toHaveBeenCalled()
    expect(wrapper.emitted('update:searchDialogVisible')).toBeFalsy()
    wrapper.unmount()
  })

  it('cancels in-flight suggestions when the dialog closes', async () => {
    mocks.GET.mockImplementationOnce(
      (_url, { signal }) =>
        new Promise((_, reject) => {
          signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')))
        })
    )
    const { wrapper, field } = await open()
    await field.setValue('vue')
    await vi.advanceTimersByTimeAsync(300)
    await wrapper.setProps({ searchDialogVisible: false })
    await flushPromises()
    expect(mocks.GET.mock.calls[0]![1].signal.aborted).toBe(true)
    expect(wrapper.emitted('searchError')).toBeFalsy()
    wrapper.unmount()
  })

  it.each([{ items: [] }, { items: [article] }])(
    'returns a full search page including empty results: $items.length',
    async ({ items }) => {
      const page = buildPage(items)
      mocks.GET.mockResolvedValueOnce(page)
      const { wrapper, field, form } = await open()
      await field.setValue('vue')
      await form.trigger('submit')
      await flushPromises()
      expect(mocks.GET).toHaveBeenCalledTimes(1)
      expect(wrapper.emitted('transSearchData')).toEqual([[page]])
      expect(wrapper.emitted('update:searchDialogVisible')).toEqual([[false]])
      wrapper.unmount()
    }
  )

  it('reports full search failures and releases the loading state', async () => {
    mocks.GET.mockRejectedValueOnce(new Error('search failed'))
    const { wrapper, field, form } = await open()
    await field.setValue('vue')
    await form.trigger('submit')
    await flushPromises()
    expect(wrapper.emitted('searchError')).toHaveLength(1)
    expect(wrapper.emitted('transSearchData')).toBeFalsy()
    expect(wrapper.emitted('update:loading')?.at(-1)).toEqual([false])
    wrapper.unmount()
  })

  it('does not replace the active feed with a cancelled page', async () => {
    let finish!: (page: SearchPage<BlogDesc>) => void
    mocks.GET.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    const { wrapper } = await open()
    const request = wrapper.vm.searchAllInfo('vue', 2)
    wrapper.vm.cancelSearch()
    finish(buildPage([article]))
    await request
    expect(mocks.GET.mock.calls[0]![1].signal.aborted).toBe(true)
    expect(wrapper.emitted('transSearchData')).toBeFalsy()
    expect(wrapper.emitted('update:searchDialogVisible')).toBeFalsy()
    wrapper.unmount()
  })

  it('debounces suggestions, ignores superseded responses and opens the keyboard selection once', async () => {
    let finish!: (page: SearchPage<BlogDesc>) => void
    mocks.GET.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    ).mockResolvedValueOnce(buildPage([article]))
    const { wrapper, field, form } = await open()
    await field.setValue('old')
    await vi.advanceTimersByTimeAsync(300)
    expect(document.querySelector('.is-loading')).not.toBeNull()
    await field.setValue('vue')
    expect(mocks.GET.mock.calls[0]![1].signal.aborted).toBe(true)
    await vi.advanceTimersByTimeAsync(300)
    finish(buildPage([]))
    await flushPromises()
    const option = document.querySelector('[role=option]')!
    expect(option.textContent).toContain('summary')
    expect(option.textContent).toContain('body')
    expect(option.querySelector('em')?.textContent).toBe('Vue')
    expect(option.querySelector('script')).toBeNull()
    await field.trigger('keydown', { key: 'ArrowDown' })
    expect(option.getAttribute('aria-selected')).toBe('true')
    await form.trigger('submit')
    expect(mocks.routerPush).toHaveBeenCalledWith({ name: 'blog', params: { id: 9 } })
    expect(mocks.GET).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('opens a clicked suggestion without a second search', async () => {
    mocks.GET.mockResolvedValueOnce(buildPage([{ ...article, highlight: undefined }]))
    const { wrapper, field } = await open()
    await field.setValue('vue')
    await vi.advanceTimersByTimeAsync(300)
    const option = new DOMWrapper(document.querySelector('[role=option]')!)
    expect(option.text()).toBe('Vue')
    await option.trigger('click')
    expect(mocks.routerPush).toHaveBeenCalledWith({ name: 'blog', params: { id: 9 } })
    expect(mocks.GET).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('keeps the current feed when the draft is cleared or dismissed', async () => {
    blogsStore().keywords = 'original'
    const { wrapper, field } = await open()
    await field.setValue('   ')
    await vi.advanceTimersByTimeAsync(300)
    await field.setValue('draft')
    await wrapper.setProps({ searchDialogVisible: false })
    await vi.advanceTimersByTimeAsync(300)
    expect(mocks.GET).not.toHaveBeenCalled()
    expect(blogsStore().keywords).toBe('original')
    expect(wrapper.emitted('transSearchData')).toBeFalsy()
    wrapper.unmount()
  })

  it('allows a full search after suggestion failure', async () => {
    mocks.GET.mockRejectedValueOnce(new Error('failed')).mockResolvedValueOnce(buildPage([article]))
    const { wrapper, field, form } = await open()
    await field.setValue(' vue ')
    await vi.advanceTimersByTimeAsync(300)
    expect(document.querySelector('[role=option]')).toBeNull()
    await form.trigger('submit')
    await flushPromises()
    expect(blogsStore().keywords).toBe('vue')
    expect(wrapper.emitted('transSearchData')).toHaveLength(1)
    wrapper.unmount()
  })
})
