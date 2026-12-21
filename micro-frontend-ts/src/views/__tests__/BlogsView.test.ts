import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia, type Pinia } from 'pinia'
import { defineComponent, h, nextTick } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { BlogDesc, BlogRecommendation, RecommendationFeed, SearchPage } from '@/type/entity'
import { Status } from '@/type/entity'
import { blogsStore, ssrDataStore } from '@/stores'

const mocks = vi.hoisted(() => ({
  GET: vi.fn(),
  routerPush: vi.fn(),
  routeQuery: {} as Record<string, string>
}))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET })
}))

vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRouter: () => ({ push: mocks.routerPush }),
  useRoute: () => ({ query: mocks.routeQuery })
}))

import BlogsView from '@/views/BlogsView.vue'

const SkeletonStub = defineComponent({
  inheritAttrs: false,
  props: { loading: { type: Boolean, default: true } },
  setup(props, { attrs, slots }) {
    return () =>
      h(
        'div',
        { ...attrs, 'data-loading': String(props.loading) },
        props.loading ? slots.template?.() : slots.default?.()
      )
  }
})

const TimelineItemStub = defineComponent({
  inheritAttrs: false,
  props: { timestamp: { type: String, default: '' } },
  setup(_, { attrs, slots }) {
    return () => h('article', { ...attrs, class: ['blog-item', attrs.class] }, slots.default?.())
  }
})

const ImageStub = defineComponent({
  props: { src: { type: String, required: true } },
  emits: ['load', 'error'],
  setup(props, { emit }) {
    return () =>
      h('img', {
        class: 'cover-image',
        src: props.src,
        onLoad: () => emit('load'),
        onError: () => emit('error')
      })
  }
})

const FooterStub = defineComponent({
  props: {
    loading: Boolean,
    hasMore: Boolean,
    error: Boolean
  },
  emits: ['load', 'retry'],
  setup(_, { emit }) {
    return () =>
      h('div', { class: 'footer-stub' }, [
        h('button', { class: 'load-more', onClick: () => emit('load') }, 'load'),
        h('button', { class: 'retry-feed', onClick: () => emit('retry') }, 'retry')
      ])
  }
})

const PassThroughStub = defineComponent({
  setup(_, { slots }) {
    return () => h('div', slots.default?.())
  }
})

const componentStubs = {
  ReadTokenItem: true,
  InfiniteScrollFooter: FooterStub,
  SearchItem: true,
  RouterLink: PassThroughStub,
  ElSkeletonItem: true,
  ElButton: PassThroughStub,
  ElCard: PassThroughStub,
  ElImage: ImageStub,
  ElLink: PassThroughStub,
  ElSkeleton: SkeletonStub,
  ElText: PassThroughStub,
  ElTimeline: PassThroughStub,
  ElTimelineItem: TimelineItemStub
}

const recommendation = (id: number): BlogRecommendation => ({
  id,
  title: `Recommendation ${id}`,
  description: `Description ${id}`,
  created: '2026-10-25 08:30:15',
  link: '',
  readCount: id
})

const blog = (id: number, link = ''): BlogDesc => ({
  id,
  title: `Blog ${id}`,
  description: `Description ${id}`,
  created: '2026-10-25',
  link,
  status: Status.NORMAL
})

const recommendationFeed = (
  content: BlogRecommendation[],
  nextCursor?: string,
  hasMore = false,
  restart = false
): RecommendationFeed => ({
  content,
  nextCursor,
  hasMore,
  restart
})

const searchPage = (content: BlogDesc[], pageNumber = 1, last = true): SearchPage<BlogDesc> => ({
  content,
  totalElements: content.length,
  pageSize: 5,
  pageNumber,
  last,
  additional: null
})

const mountBlogs = (pinia: Pinia = createPinia()): VueWrapper => {
  setActivePinia(pinia)
  return mount(BlogsView, {
    global: {
      plugins: [pinia],
      stubs: componentStubs
    }
  })
}

const cards = (wrapper: VueWrapper) => wrapper.findAll('.blog-item .title')

describe('BlogsView feed', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    mocks.routeQuery = {}
  })

  afterEach(() => {
    vi.useRealTimers()
  })

  it('shows recommendations below the admin link without page controls', async () => {
    mocks.GET.mockResolvedValueOnce(recommendationFeed([recommendation(1)]))
    const wrapper = mountBlogs()
    await flushPromises()

    expect(mocks.GET).toHaveBeenCalledWith(
      '/public/blog/recommendations',
      expect.objectContaining({ signal: expect.anything() })
    )
    expect(cards(wrapper).map((card) => card.text())).toEqual(['Recommendation 1'])
    expect(wrapper.find('.el-pagination').exists()).toBe(false)
    expect(wrapper.html().indexOf('进入后台')).toBeLessThan(
      wrapper.html().indexOf('Recommendation 1')
    )
    expect(wrapper.text()).not.toContain('推荐阅读')
    wrapper.unmount()
  })

  it('renders recommendations with the article card layout', async () => {
    mocks.GET.mockResolvedValueOnce(
      recommendationFeed([{ ...recommendation(1), link: 'https://cdn.example/1.png' }])
    )
    const wrapper = mountBlogs()
    await flushPromises()

    const items = wrapper.findAllComponents(TimelineItemStub)
    expect(items.map((item) => item.props('timestamp'))).toEqual(['2026-10-25 08:30:15'])
    expect(wrapper.find('.cover-image').attributes('src')).toBe('https://cdn.example/1.png')
    expect(wrapper.find('.blog-item').text()).toContain('Description 1')
    wrapper.unmount()
  })

  it('appends and de-duplicates recommendation pages', async () => {
    mocks.GET.mockResolvedValueOnce(
      recommendationFeed([recommendation(1), recommendation(2)], 'cursor-1', true)
    ).mockResolvedValueOnce(recommendationFeed([recommendation(2), recommendation(3)]))
    const wrapper = mountBlogs()
    await flushPromises()

    await wrapper.get('.load-more').trigger('click')
    await flushPromises()

    expect(mocks.GET).toHaveBeenLastCalledWith(
      '/public/blog/recommendations?cursor=cursor-1',
      expect.objectContaining({ signal: expect.anything() })
    )
    expect(cards(wrapper).map((card) => card.text())).toEqual([
      'Recommendation 1',
      'Recommendation 2',
      'Recommendation 3'
    ])
    wrapper.unmount()
  })

  it('replaces the current feed when the recommendation snapshot restarts', async () => {
    mocks.GET.mockResolvedValueOnce(
      recommendationFeed([recommendation(1), recommendation(2)], 'expired-cursor', true)
    ).mockResolvedValueOnce(recommendationFeed([recommendation(3)], undefined, false, true))
    const wrapper = mountBlogs()
    await flushPromises()

    await wrapper.get('.load-more').trigger('click')
    await flushPromises()

    expect(cards(wrapper).map((card) => card.text())).toEqual(['Recommendation 3'])
    expect(wrapper.findComponent(FooterStub).props('hasMore')).toBe(false)
    wrapper.unmount()
  })

  it('shows titles immediately while cover images are pending', async () => {
    mocks.routeQuery = { q: 'vue' }
    mocks.GET.mockResolvedValueOnce(searchPage([blog(9, '/slow.jpg')]))
    const wrapper = mountBlogs()
    await flushPromises()
    expect(cards(wrapper)[0]?.text()).toBe('Blog 9')
    expect(wrapper.find('.cover-image').exists()).toBe(true)
    expect(mocks.GET).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('retries page one even when the result is empty', async () => {
    mocks.routeQuery = { q: 'vue' }
    mocks.GET.mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(searchPage([]))
    const wrapper = mountBlogs()
    await flushPromises()
    await wrapper.get('.retry-feed').trigger('click')
    await flushPromises()
    expect(mocks.GET.mock.calls.map(([url]) => url)).toEqual(
      Array(2).fill(expect.stringContaining('currentPage=1'))
    )
    expect(wrapper.text()).toContain('未找到相关文章')
    wrapper.unmount()
  })

  it('retries the failed page without clearing earlier search results', async () => {
    mocks.routeQuery = { q: 'vue' }
    mocks.GET.mockResolvedValueOnce(searchPage([blog(1)], 1, false))
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(searchPage([blog(1), blog(2)], 2))
    const wrapper = mountBlogs()
    await flushPromises()
    await wrapper.get('.load-more').trigger('click')
    await flushPromises()
    expect(cards(wrapper)).toHaveLength(1)
    await wrapper.get('.retry-feed').trigger('click')
    await flushPromises()
    expect(mocks.GET.mock.calls[1]![0]).toContain('currentPage=2')
    expect(mocks.GET.mock.calls[2]![0]).toBe(mocks.GET.mock.calls[1]![0])
    expect(cards(wrapper)).toHaveLength(2)
    wrapper.unmount()
  })

  it('cancels an old query on unmount and ignores its late result', async () => {
    mocks.routeQuery = { q: 'old' }
    let finish!: (page: SearchPage<BlogDesc>) => void
    mocks.GET.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    ).mockResolvedValueOnce(searchPage([blog(2)]))
    const old = mountBlogs()
    old.unmount()
    expect(mocks.GET.mock.calls[0]![1].signal.aborted).toBe(true)
    mocks.routeQuery = { q: 'new' }
    const current = mountBlogs()
    finish(searchPage([blog(1)]))
    await flushPromises()
    expect(cards(current).map((x) => x.text())).toEqual(['Blog 2'])
    current.unmount()
  })

  it('renders the submitted suggestion page without another request', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    mocks.routeQuery = { q: 'vue' }
    blogsStore(pinia).submitSearch({
      term: 'vue',
      controller: new AbortController(),
      result: Promise.resolve(searchPage([blog(7)])),
      expires: Date.now() + 5000
    })
    const wrapper = mountBlogs(pinia)
    await flushPromises()
    expect(cards(wrapper).map((card) => card.text())).toEqual(['Blog 7'])
    expect(mocks.GET).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('uses hydrated SSR data without requesting the first recommendation page again', async () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    ssrDataStore(pinia).set('blog-feed:recommendations:1', {
      kind: 'recommendations',
      feed: recommendationFeed([recommendation(1)])
    })

    const wrapper = mountBlogs(pinia)
    await nextTick()

    expect(mocks.GET).not.toHaveBeenCalled()
    expect(cards(wrapper).map((card) => card.text())).toEqual(['Recommendation 1'])
    wrapper.unmount()
  })

  it('keeps loaded content when the next recommendation page fails and retries it', async () => {
    mocks.GET.mockResolvedValueOnce(recommendationFeed([recommendation(1)], 'cursor-1', true))
      .mockRejectedValueOnce(new Error('offline'))
      .mockResolvedValueOnce(recommendationFeed([recommendation(2)]))
    const wrapper = mountBlogs()
    await flushPromises()

    await wrapper.get('.load-more').trigger('click')
    await flushPromises()

    expect(cards(wrapper)).toHaveLength(1)
    expect(wrapper.findComponent(FooterStub).props('error')).toBe(true)

    await wrapper.get('.retry-feed').trigger('click')
    await flushPromises()

    expect(mocks.GET).toHaveBeenLastCalledWith(
      '/public/blog/recommendations?cursor=cursor-1',
      expect.objectContaining({ signal: expect.anything() })
    )
    expect(cards(wrapper)).toHaveLength(2)
    wrapper.unmount()
  })

  it('clears only q and lets the new route request recommendations', async () => {
    mocks.routeQuery = { q: 'vue', other: 'keep' }
    mocks.GET.mockResolvedValueOnce(searchPage([blog(9)]))
    const wrapper = mountBlogs()
    await flushPromises()
    await wrapper.get('.door').trigger('click')
    expect(mocks.routerPush).toHaveBeenCalledWith({
      name: 'blogs',
      query: { q: undefined, other: 'keep' }
    })
    expect(mocks.GET).toHaveBeenCalledOnce()
    wrapper.unmount()
  })
})
