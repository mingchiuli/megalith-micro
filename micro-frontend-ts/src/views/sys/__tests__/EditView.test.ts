import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import { expect, it, vi } from 'vitest'
import SystemView from '@/views/sys/SystemView.vue'
import EditView from '@/views/sys/EditView.vue'

const mocks = vi.hoisted(() => ({ POST: vi.fn(), moduleLoaded: vi.fn() }))
vi.mock('@/http/http', () => ({ useHttp: () => ({ POST: mocks.POST }) }))
vi.mock('@/config/editorDraft', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/config/editorDraft')>()),
  loadEditorMetadataDraft: async () => undefined,
  loadEditorRecoveryDrafts: async () => [],
  readPersistedYjsDraft: async () => ''
}))
vi.mock('@/components/sys/EditorItem.vue', () => {
  mocks.moduleLoaded()
  return {
    default: {
      props: ['blogId'],
      template: '<div class="editor" :data-id="blogId" />'
    }
  }
})

it('loads the module during allocation and keeps the form only for the assigned draft', async () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/sys',
        component: SystemView,
        children: [{ path: 'edit', name: 'system-edit', component: EditView }]
      }
    ]
  })
  const draft = Promise.withResolvers<{ id: number }>()
  const ticket = Promise.withResolvers<unknown>()
  const opened = (id: number) => ({
    editor: {
      id,
      title: '',
      description: '',
      link: '',
      content: '',
      status: 0,
      collaborationEpoch: 'epoch',
      sensitiveContentList: [],
      permissions: { manageAssets: false, manageMetadata: true }
    },
    collaboration: { expiresAt: Date.now() + 60_000 }
  })
  mocks.POST.mockReturnValueOnce(draft.promise)
    .mockReturnValueOnce(ticket.promise)
    .mockResolvedValueOnce(opened(43))
  await router.push('/sys/edit')
  const wrapper = mount(RouterView, {
    global: {
      plugins: [router, createPinia(), ElementPlus],
      stubs: {
        SideMenuItem: true,
        HeaderTabsItem: true,
        BackHeaderItem: true,
        MyFooterItem: true,
        BlogMetadataFields: true,
        BlogCoverField: true
      }
    }
  })
  try {
    await vi.waitFor(() => expect(mocks.moduleLoaded).toHaveBeenCalledOnce())
    expect(mocks.POST).toHaveBeenCalledExactlyOnceWith('/sys/blog/draft/new?bootstrap=true', {})
    const form = wrapper.get('form').element
    expect(wrapper.find('.editor-loading').exists()).toBe(true)
    draft.resolve({ id: 42 })
    await flushPromises()
    expect(router.currentRoute.value.query.id).toBe('42')
    expect(wrapper.get('form').element).toBe(form)
    expect(wrapper.find('.editor-loading').exists()).toBe(true)
    expect(mocks.POST).toHaveBeenLastCalledWith(
      '/sys/blog/edit/ticket?blogId=42&bootstrap=true',
      {}
    )
    ticket.resolve(opened(42))
    await flushPromises()
    expect(wrapper.get('.editor').attributes('data-id')).toBe('42')
    expect(wrapper.find('.editor-loading').exists()).toBe(false)

    await router.push('/sys/edit?id=43')
    await flushPromises()
    expect(wrapper.get('form').element).not.toBe(form)
    expect(wrapper.get('.editor').attributes('data-id')).toBe('43')
    expect(mocks.POST).toHaveBeenCalledTimes(3)
  } finally {
    wrapper.unmount()
  }
})
