import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { DOMWrapper, mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'

const mocks = vi.hoisted(() => ({ GET: vi.fn() }))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET })
}))

import { blogsStore } from '@/stores'
import SearchItem from '@/components/SearchItem.vue'
import type { SearchPage, BlogDesc } from '@/type/entity'

const buildPage = (content: BlogDesc[]): SearchPage<BlogDesc> => ({
  content,
  pageSize: 10,
  totalElements: content.length,
  pageNumber: 1,
  additional: null
})

const mountSearch = (keywords = 'original') =>
  mount(SearchItem, {
    attachTo: document.body,
    props: {
      keywords,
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

  const open = async (keywords?: string) => {
    const wrapper = mountSearch(keywords)
    await flushPromises()
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const field = new DOMWrapper(document.querySelector('input')!)
    const form = new DOMWrapper(document.querySelector('form')!)
    return { wrapper, field, form }
  }

  it('opens the search dialog without requesting suggestions or rankings', async () => {
    const { wrapper, field } = await open('')
    expect(document.body.textContent).not.toContain('本周阅读排行')
    expect(field.attributes('role')).toBe('combobox')
    expect(field.attributes('aria-expanded')).toBe('false')
    expect(document.querySelector('button[type=submit]:disabled')).not.toBeNull()
    expect(mocks.GET).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('ignores a blank submission without clearing the feed', async () => {
    const { wrapper, field, form } = await open()
    await field.setValue('   ')
    await form.trigger('submit')
    expect(wrapper.props('keywords')).toBe('original')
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
    expect(wrapper.emitted('search')).toBeFalsy()
    wrapper.unmount()
  })

  it('submits only the trimmed term and leaves full search to the feed', async () => {
    const { wrapper, field, form } = await open()
    await field.setValue('  vue  ')
    await form.trigger('submit')
    expect(mocks.GET).not.toHaveBeenCalled()
    expect(wrapper.emitted('search')).toEqual([['vue']])
    expect(wrapper.emitted('update:searchDialogVisible')).toEqual([[false]])
    wrapper.unmount()
  })

  it('distinguishes empty suggestions from service failure', async () => {
    mocks.GET.mockResolvedValueOnce(buildPage([]))
    const { wrapper, field } = await open()
    await field.setValue('no match')
    await vi.advanceTimersByTimeAsync(300)
    expect(document.querySelector('.search-hint')?.textContent).toContain('未找到相关文章')
    wrapper.unmount()
  })

  it('requests only the last term after a full quiet interval', async () => {
    mocks.GET.mockResolvedValueOnce(buildPage([article]))
    const { wrapper, field } = await open()
    await field.setValue('vu')
    await vi.advanceTimersByTimeAsync(250)
    await field.setValue('  vue  ')
    await vi.advanceTimersByTimeAsync(299)
    expect(mocks.GET).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(1)
    expect(mocks.GET).toHaveBeenCalledOnce()
    const url = new URL(mocks.GET.mock.calls[0]![0], 'https://search.test')
    expect(url.searchParams.get('keywords')).toBe('vue')
    wrapper.unmount()
  })

  it('ignores superseded responses and opens the keyboard selection once', async () => {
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
    expect(wrapper.emitted('select')).toEqual([[expect.objectContaining({ id: 9 })]])
    expect(mocks.GET).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('hands the matching in-flight full page to the feed exactly once on submit', async () => {
    const page = Promise.withResolvers<SearchPage<BlogDesc>>()
    mocks.GET.mockReturnValueOnce(page.promise)
    const { wrapper, field, form } = await open()
    await field.setValue('vue')
    await vi.advanceTimersByTimeAsync(300)
    expect(mocks.GET.mock.calls[0]![0]).toContain('allInfo=true')
    await form.trigger('submit')
    wrapper.unmount()
    const feed = blogsStore()
    const submitted = feed.takeSearch('vue')!
    expect(submitted.controller.signal.aborted).toBe(false)
    expect(feed.takeSearch('vue')).toBeUndefined()
    page.resolve(buildPage([article]))
    expect((await submitted.result).content).toEqual([article])
  })

  it('opens a clicked suggestion without a second search', async () => {
    mocks.GET.mockResolvedValueOnce(buildPage([{ ...article, highlight: undefined }]))
    const { wrapper, field } = await open()
    await field.setValue('vue')
    await vi.advanceTimersByTimeAsync(300)
    const option = new DOMWrapper(document.querySelector('[role=option]')!)
    expect(option.text()).toBe('Vue')
    await option.trigger('click')
    expect(wrapper.emitted('select')).toEqual([[expect.objectContaining({ id: 9 })]])
    expect(mocks.GET).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('keeps the current feed when the draft is cleared or dismissed', async () => {
    const { wrapper, field } = await open()
    await field.setValue('   ')
    await vi.advanceTimersByTimeAsync(300)
    await field.setValue('draft')
    await wrapper.setProps({ searchDialogVisible: false })
    await vi.advanceTimersByTimeAsync(300)
    expect(mocks.GET).not.toHaveBeenCalled()
    expect(wrapper.props('keywords')).toBe('original')
    expect(wrapper.emitted('search')).toBeFalsy()
    wrapper.unmount()
  })

  it('allows a full search after suggestion failure', async () => {
    mocks.GET.mockRejectedValueOnce(new Error('failed')).mockResolvedValueOnce(buildPage([article]))
    const { wrapper, field, form } = await open()
    await field.setValue(' vue ')
    await vi.advanceTimersByTimeAsync(300)
    expect(document.querySelector('[role=option]')).toBeNull()
    expect(document.querySelector('.search-hint')?.textContent).toContain('暂时无法获取建议')
    await form.trigger('submit')
    await flushPromises()
    expect(wrapper.emitted('search')).toEqual([['vue']])
    wrapper.unmount()
  })
})
