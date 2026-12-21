import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElPopover, ElTable, ElTableColumn } from 'element-plus'
import { defineComponent, h } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ButtonAuth, Status, type BlogSys, type BlogVersion, type PageAdapter } from '@/type/entity'

const mocks = vi.hoisted(() => ({
  GET: vi.fn(),
  POST: vi.fn(),
  DOWNLOAD: vi.fn(),
  push: vi.fn(),
  allowed: new Set<string>()
}))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET, POST: mocks.POST, DOWNLOAD: mocks.DOWNLOAD })
}))

vi.mock('@/utils/permissions', () => ({
  checkButtonAuth: (name: string) => mocks.allowed.has(name),
  getButtonType: () => 'primary',
  getButtonTitle: (name: string) => name
}))

vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRouter: () => ({ push: mocks.push })
}))

import BlogsView from '@/views/sys/BlogsView.vue'

const VersionPanelStub = defineComponent({
  props: {
    visible: Boolean,
    blogId: Number
  },
  emits: ['update:visible', 'restored'],
  setup(props) {
    return () =>
      h('div', {
        class: 'version-panel-stub',
        'data-blog-id': String(props.blogId),
        'data-visible': String(props.visible)
      })
  }
})

const blog = (status: Status): BlogSys => ({
  id: 7,
  title: 'Article',
  description: 'Description',
  created: '2026-10-28 12:00:00',
  updated: '2026-10-28 12:00:00',
  content: 'Content',
  readCount: 1,
  status,
  hasDraft: false,
  draftNewer: false,
  link: ''
})

const blogPage = (status: Status): PageAdapter<BlogSys> => ({
  content: [blog(status)],
  totalElements: 1,
  pageSize: 5,
  pageNumber: 1
})

const mountView = async (): Promise<VueWrapper> => {
  const pinia = createPinia()
  setActivePinia(pinia)
  const wrapper = mount(BlogsView, {
    global: {
      plugins: [pinia, ElementPlus],
      stubs: { BlogVersionPanel: VersionPanelStub }
    }
  })
  await flushPromises()
  return wrapper
}

const buttonWithText = (wrapper: VueWrapper, text: string) =>
  wrapper.findAll('button').find((button) => button.text() === text)

describe('admin BlogsView row actions', () => {
  beforeEach(() => {
    mocks.allowed = new Set([
      ButtonAuth.SYS_EDIT_VERSIONS,
      ButtonAuth.SYS_EDIT_STATUS,
      ButtonAuth.SYS_BLOG_PASSWORD,
      ButtonAuth.SYS_BLOG_DELETE
    ])
    mocks.POST.mockResolvedValue(null)
  })

  afterEach(() => vi.clearAllMocks())

  it('requests a long body only once when its preview is opened', async () => {
    mocks.GET.mockResolvedValueOnce({
      ...blogPage(Status.NORMAL),
      content: [{ ...blog(Status.NORMAL), bodyRef: { adminRevision: 8, draft: true } }]
    }).mockResolvedValueOnce('full draft body')
    const wrapper = await mountView()
    expect(mocks.GET).toHaveBeenCalledOnce()
    const popover = wrapper
      .findAllComponents(ElPopover)
      .find((pop) => pop.props('showAfter') === 1000)!
    popover.vm.$emit('show')
    popover.vm.$emit('show')
    await flushPromises()
    popover.vm.$emit('show')
    expect(mocks.GET).toHaveBeenCalledTimes(2)
    expect(mocks.GET.mock.calls[1]![0]).toBe(
      '/sys/blog/blogs?previewId=7&adminRevision=8&draft=true'
    )
    wrapper.unmount()
  })

  it('opens the version history for the selected article', async () => {
    mocks.GET.mockResolvedValue(blogPage(Status.NORMAL))
    const wrapper = await mountView()

    await buttonWithText(wrapper, '版本历史')!.trigger('click')
    await flushPromises()

    const panel = wrapper.getComponent(VersionPanelStub)
    expect(panel.props('blogId')).toBe(7)
    expect(panel.props('visible')).toBe(true)
    expect(buttonWithText(wrapper, '版本历史')!.classes()).toContain('el-button--info')
    wrapper.unmount()
  })

  it.each([
    [1280, 420],
    [320, 216]
  ])('keeps the final column resizable at %ipx', async (width, minimum) => {
    const viewport = vi.spyOn(document.body, 'clientWidth', 'get').mockReturnValue(width)
    mocks.GET.mockResolvedValue(blogPage(Status.NORMAL))
    const wrapper = await mountView()

    viewport.mockRestore()
    expect(wrapper.findComponent(ElTable).props()).toMatchObject({ allowDragLastColumn: true })
    const operationColumn = wrapper
      .findAllComponents(ElTableColumn)
      .find(
        (column) =>
          (column.props as unknown as (name: string) => unknown)('className') === 'operation-column'
      )
    expect((operationColumn?.props as unknown as (name: string) => unknown)('minWidth')).toBe(
      minimum
    )
    wrapper.unmount()
  })

  it('takes a public article offline and refreshes the list', async () => {
    mocks.GET.mockResolvedValue(blogPage(Status.NORMAL))
    const wrapper = await mountView()
    const initialRequests = mocks.GET.mock.calls.length

    await buttonWithText(wrapper, '下线')!.trigger('click')
    await flushPromises()

    expect(mocks.POST).toHaveBeenCalledWith('/sys/blog/7/offline', {})
    expect(buttonWithText(wrapper, '下线')!.classes()).toContain('el-button--warning')
    expect(mocks.GET.mock.calls.length).toBeGreaterThan(initialRequests)
    wrapper.unmount()
  })

  it('brings a hidden article back online', async () => {
    mocks.GET.mockResolvedValue(blogPage(Status.BLOCK))
    const wrapper = await mountView()

    await buttonWithText(wrapper, '重新上线')!.trigger('click')
    await flushPromises()

    expect(mocks.POST).toHaveBeenCalledWith('/sys/blog/7/online', {})
    expect(buttonWithText(wrapper, '重新上线')!.classes()).toContain('el-button--success')
    wrapper.unmount()
  })

  it('does not offer status changes for draft articles', async () => {
    mocks.GET.mockResolvedValue(blogPage(Status.DRAFT))
    const wrapper = await mountView()

    expect(buttonWithText(wrapper, '下线')).toBeUndefined()
    expect(buttonWithText(wrapper, '重新上线')).toBeUndefined()
    expect(buttonWithText(wrapper, '版本历史')).toBeDefined()
    wrapper.unmount()
  })

  it('updates the visible row immediately after restoring a version', async () => {
    mocks.GET.mockResolvedValue({
      ...blogPage(Status.NORMAL),
      content: [{ ...blog(Status.NORMAL), hasDraft: true, draftNewer: true }]
    })
    const wrapper = await mountView()
    await buttonWithText(wrapper, '版本历史')!.trigger('click')
    await flushPromises()
    const restored: BlogVersion = {
      id: 9,
      blogId: 7,
      versionNo: 2,
      origin: 'PUBLICATION',
      title: 'Restored title',
      firstPublishedAt: '2026-10-28 12:00:00',
      createdBy: 1,
      createdAt: '2026-10-28 12:00:00',
      description: 'Restored description',
      content: 'Restored content',
      link: 'https://cdn.example/restored.png',
      renderMode: 'NORMAL',
      sensitiveContent: []
    }

    wrapper.getComponent(VersionPanelStub).vm.$emit('restored', restored)
    await flushPromises()

    expect(wrapper.text()).toContain('Restored title')
    expect(wrapper.text()).toContain('Restored description')
    expect(wrapper.text()).toContain('Restored content')
    expect(wrapper.text()).not.toContain('有草稿')
    wrapper.unmount()
  })
})
