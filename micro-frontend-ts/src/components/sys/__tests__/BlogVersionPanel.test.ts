import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElDrawer, ElMessageBox, ElTableColumn } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { BlogVersion, BlogVersionSummary, PageAdapter } from '@/type/entity'

const mocks = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn() }))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET, POST: mocks.POST })
}))

vi.mock('@/utils/permissions', () => ({
  checkButtonAuth: () => true
}))

import BlogVersionPanel from '@/components/sys/BlogVersionPanel.vue'

const setPanelProps = (
  wrapper: ReturnType<typeof mount>,
  props: Record<string, unknown>
): Promise<void> =>
  (wrapper.setProps as unknown as (nextProps: Record<string, unknown>) => Promise<void>)(props)

const versionPage = (blogId: number): PageAdapter<BlogVersionSummary> => ({
  content: [
    {
      id: blogId * 10,
      blogId,
      versionNo: 1,
      origin: 'DRAFT',
      title: `Article ${blogId}`,
      createdBy: 1,
      createdAt: '2026-10-28 12:00:00'
    }
  ],
  totalElements: 1,
  pageSize: 10,
  pageNumber: 1
})

describe('BlogVersionPanel', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.GET.mockReset()
    mocks.POST.mockReset()
  })

  afterEach(() => vi.restoreAllMocks())

  it('discards stale previews and cancels comparisons on drawer close', async () => {
    const page = versionPage(11)
    mocks.GET.mockResolvedValueOnce(page)
    const wrapper = mount(BlogVersionPanel, {
      props: { blogId: 11, visible: true },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()
    const state = (
      wrapper.vm as unknown as {
        $: {
          setupState: {
            viewVersion: (version: BlogVersionSummary) => Promise<void>
            compareWithPrevious: (version: BlogVersionSummary) => Promise<void>
            selectedVersion?: BlogVersion
            comparison?: unknown
          }
        }
      }
    ).$.setupState
    const old = Promise.withResolvers<BlogVersionSummary>()
    const first = page.content[0]!
    const next = { ...first, id: 111, versionNo: 2 }
    mocks.GET.mockReturnValueOnce(old.promise).mockResolvedValueOnce(next)
    const pending = state.viewVersion(first)
    await state.viewVersion(next)
    old.resolve(first)
    await pending
    expect(mocks.GET.mock.calls[1]![1].signal.aborted).toBe(true)
    expect(state.selectedVersion?.id).toBe(next.id)

    const compare = Promise.withResolvers<unknown>()
    mocks.GET.mockReturnValueOnce(compare.promise)
    const loading = state.compareWithPrevious(next)
    await setPanelProps(wrapper, { visible: false })
    expect(mocks.GET.mock.calls[3]![1].signal.aborted).toBe(true)
    compare.resolve({ previous: first, current: next })
    await loading
    expect(state.comparison).toBeUndefined()
    wrapper.unmount()
  })

  it('loads versions when opened and reloads when the article changes', async () => {
    mocks.GET.mockImplementation((url: string) => {
      const blogId = url.includes('/blog/11/') ? 11 : 12
      return Promise.resolve(versionPage(blogId))
    })
    const wrapper = mount(BlogVersionPanel, {
      props: {
        blogId: 11,
        visible: true
      },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    expect(mocks.GET).toHaveBeenCalledWith('/sys/blog/11/versions?currentPage=1&size=10')

    await setPanelProps(wrapper, { blogId: 12 })
    await flushPromises()

    expect(mocks.GET).toHaveBeenLastCalledWith('/sys/blog/12/versions?currentPage=1&size=10')
    expect(mocks.GET).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('reloads when the drawer is reopened', async () => {
    mocks.GET.mockResolvedValue(versionPage(11))
    const wrapper = mount(BlogVersionPanel, {
      props: {
        blogId: 11,
        visible: true
      },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    await setPanelProps(wrapper, { visible: false })
    await setPanelProps(wrapper, { visible: true })
    await flushPromises()

    expect(mocks.GET).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('uses a compact drawer with only the essential version columns', async () => {
    mocks.GET.mockResolvedValue(versionPage(11))
    const wrapper = mount(BlogVersionPanel, {
      props: {
        blogId: 11,
        visible: true
      },
      global: { plugins: [ElementPlus] }
    })
    await flushPromises()

    expect(wrapper.findComponent(ElDrawer).props('size')).toBe('min(720px, 50vw)')
    const labels = wrapper
      .findAllComponents(ElTableColumn)
      .map((column) => (column.props as unknown as (name: string) => unknown)('label'))
    expect(labels).not.toContain('来源')
    expect(labels).not.toContain('标题')
    wrapper.unmount()
  })

  it.each(['combined', 'legacy', 'readback failed'])(
    'restores without prefetch or replay: %s',
    async (mode) => {
      const page = versionPage(11)
      const summary = {
        ...page.content[0]!,
        firstPublishedAt: '2026-10-28 12:00:00',
        currentPublished: false
      }
      const restored: BlogVersion = {
        ...summary,
        description: 'restored description',
        content: 'restored content',
        link: '',
        renderMode: 'NORMAL',
        sensitiveContent: []
      }
      mocks.GET.mockResolvedValueOnce({ ...page, content: [summary] })
      if (mode === 'legacy') mocks.GET.mockResolvedValueOnce(restored)
      if (mode === 'readback failed') mocks.GET.mockRejectedValueOnce(new Error('failed'))
      mocks.POST.mockResolvedValue(mode === 'combined' ? restored : null)
      vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
      const wrapper = mount(BlogVersionPanel, {
        props: {
          blogId: 11,
          visible: true
        },
        global: { plugins: [ElementPlus] }
      })
      await flushPromises()

      const setupState = (
        wrapper.vm as unknown as {
          $: {
            setupState: {
              restoreVersion: (version: BlogVersionSummary) => Promise<void>
            }
          }
        }
      ).$.setupState
      await setupState.restoreVersion(summary)
      await flushPromises()

      expect(mocks.POST).toHaveBeenCalledExactlyOnceWith(
        '/sys/blog/11/publish?bootstrap=true&revisionId=110',
        { revisionId: 110 }
      )
      expect(mocks.GET).toHaveBeenCalledTimes(mode === 'combined' ? 1 : 2)
      if (mode !== 'combined')
        expect(mocks.POST.mock.invocationCallOrder[0]).toBeLessThan(
          mocks.GET.mock.invocationCallOrder[1]!
        )
      expect(wrapper.emitted('restored')?.[0]?.[0]).toEqual(
        mode === 'readback failed' ? undefined : restored
      )
      wrapper.unmount()
    }
  )
})
