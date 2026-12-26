import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElPagination } from 'element-plus'
import * as ElIcons from '@element-plus/icons-vue'
import type { Component } from 'vue'
import type { PageAdapter } from '@/type/entity'

const mocks = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn(), DOWNLOAD: vi.fn(), push: vi.fn() }))

vi.mock('@/http/http', () => ({
  useHttp: () => ({ GET: mocks.GET, POST: mocks.POST, DOWNLOAD: mocks.DOWNLOAD })
}))
vi.mock('@/utils/permissions', () => ({
  checkButtonAuth: () => false,
  getButtonType: () => '',
  getButtonTitle: (name: string) => name
}))
vi.mock('vue-router', async (importOriginal) => ({
  ...(await importOriginal<typeof import('vue-router')>()),
  useRouter: () => ({ push: mocks.push })
}))

import AuthorityView from '@/views/sys/AuthorityView.vue'
import BlogsView from '@/views/sys/BlogsView.vue'
import DeleteView from '@/views/sys/DeleteView.vue'
import MenusView from '@/views/sys/MenusView.vue'
import ServicesView from '@/views/sys/ServicesView.vue'
import UsersView from '@/views/sys/UsersView.vue'

const emptyPage: PageAdapter<never> = {
  content: [],
  totalElements: 0,
  pageSize: 5,
  pageNumber: 1
}

const mountView = async (component: Component) => {
  const wrapper = mount(component, {
    global: { plugins: [createPinia(), ElementPlus], components: { ...ElIcons } }
  })
  await flushPromises()
  return wrapper
}

describe('admin list views', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    mocks.GET.mockImplementation((url: string) => {
      if (url.startsWith('/sys/user/page/')) {
        return Promise.resolve(
          url.includes('bootstrap=true') ? { users: emptyPage, roles: [] } : emptyPage
        )
      }
      if (url.startsWith('/sys/authority/list'))
        return Promise.resolve({ authorities: [], services: [] })
      if (url.startsWith('/sys/blog/blogs') || url.startsWith('/sys/blog/deleted')) {
        return Promise.resolve(emptyPage)
      }
      return Promise.resolve([])
    })
  })

  afterEach(() => vi.clearAllMocks())

  it.each([
    [UsersView, emptyPage, '/sys/role/valid/all'],
    [AuthorityView, [], '/sys/service/list']
  ] as const)(
    'loads the separate directory for a legacy response (%s)',
    async (view, legacy, directory) => {
      mocks.GET.mockResolvedValueOnce(legacy)
      const wrapper = await mountView(view)
      expect(mocks.GET).toHaveBeenCalledTimes(2)
      expect(mocks.GET).toHaveBeenLastCalledWith(directory)
      wrapper.unmount()
    }
  )

  it.each([
    ['users', UsersView, '/sys/user/page/1?size=5&bootstrap=true'],
    ['authorities', AuthorityView, '/sys/authority/list?bootstrap=true'],
    ['services', ServicesView, '/sys/service/list'],
    ['menus', MenusView, '/sys/menu/list'],
    ['recycle bin', DeleteView, '/sys/blog/deleted?currentPage=1&size=5'],
    ['blogs', BlogsView, '/sys/blog/blogs?currentPage=1&size=5&compact=true']
  ])('loads the %s list through its dedicated endpoint', async (_, view, endpoint) => {
    const wrapper = await mountView(view)
    expect(mocks.GET).toHaveBeenCalledExactlyOnceWith(endpoint)
    wrapper.unmount()
  })

  it('keeps the bootstrapped role directory while paging users', async () => {
    mocks.GET.mockResolvedValueOnce({
      users: { ...emptyPage, totalElements: 12 },
      roles: [{ code: 'writer', name: 'Writer' }]
    })
    const wrapper = await mountView(UsersView)
    mocks.GET.mockResolvedValueOnce({
      ...emptyPage,
      totalElements: 12,
      pageNumber: 2,
      content: [
        {
          id: 1,
          username: 'user',
          roles: ['writer'],
          status: 0,
          created: '',
          updated: '',
          lastLogin: ''
        }
      ]
    })
    wrapper.getComponent(ElPagination).vm.$emit('current-change', 2)
    await flushPromises()
    expect(mocks.GET.mock.calls.map(([url]) => url)).toEqual([
      '/sys/user/page/1?size=5&bootstrap=true',
      '/sys/user/page/2?size=5'
    ])
    expect(wrapper.text()).toContain('Writer')
    wrapper.unmount()
  })
})
