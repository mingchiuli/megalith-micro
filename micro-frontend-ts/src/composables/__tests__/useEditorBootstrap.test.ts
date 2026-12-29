import { createSSRApp, defineComponent, h, ref } from 'vue'
import { AxiosError } from 'axios'
import { renderToString } from '@vue/server-renderer'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { useEditorBootstrap } from '@/composables/useEditorBootstrap'

const http = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn() }))
vi.mock('@/http/http', () => ({ useHttp: () => http }))

const editor = { id: 42, collaborationEpoch: 'epoch', content: 'body' }
const collaboration = {
  ticket: 'initial',
  roomId: 'blog:42:epoch',
  collaborationEpoch: 'epoch',
  expiresAt: 0
}
const apply = vi.fn()
const host = defineComponent({
  setup() {
    const bootstrap = useEditorBootstrap(ref('42'), apply)
    return { ...bootstrap }
  },
  render: () => h('div')
})

describe('editor bootstrap', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    collaboration.expiresAt = Date.now() + 60_000
  })

  it('uses the new draft response once, only after navigation to that ID', async () => {
    const id = ref<string>()
    const wrapper = mount(
      defineComponent({
        setup: () => useEditorBootstrap(id, apply),
        render: () => h('div')
      })
    )
    http.POST.mockResolvedValueOnce({ editor, collaboration })
    const draft = await wrapper.vm.allocateDraft()
    expect(apply).not.toHaveBeenCalled()
    expect(wrapper.vm.takeTicket()).toBeUndefined()
    id.value = String(draft.id)
    await flushPromises()
    expect(http.POST).toHaveBeenCalledExactlyOnceWith('/sys/blog/draft/new?bootstrap=true', {})
    expect(http.GET).not.toHaveBeenCalled()
    expect(apply).toHaveBeenCalledExactlyOnceWith(editor)
    expect(wrapper.vm.takeTicket()).toEqual(collaboration)
    expect(wrapper.vm.takeTicket()).toBeUndefined()

    http.POST.mockResolvedValueOnce({ editor, collaboration })
    await wrapper.vm.load()
    expect(http.POST).toHaveBeenLastCalledWith('/sys/blog/edit/ticket?blogId=42&bootstrap=true', {})
    wrapper.unmount()
  })

  it('opens only in the browser and consumes the bundled lease once', async () => {
    await renderToString(createSSRApp(host))
    expect(http.POST).not.toHaveBeenCalled()
    http.POST.mockResolvedValue({ editor, collaboration })
    const wrapper = mount(host)
    await flushPromises()
    expect(http.POST).toHaveBeenCalledExactlyOnceWith(
      '/sys/blog/edit/ticket?blogId=42&bootstrap=true',
      {}
    )
    expect(http.GET).not.toHaveBeenCalled()
    expect(apply).toHaveBeenCalledExactlyOnceWith(editor)
    expect(wrapper.vm.takeTicket()).toEqual(collaboration)
    expect(wrapper.vm.takeTicket()).toBeUndefined()
    wrapper.unmount()
  })

  it('fetches the editor separately for legacy tickets and drops near-expiry leases', async () => {
    http.POST.mockResolvedValue({ ...collaboration, expiresAt: Date.now() + 1000 })
    http.GET.mockResolvedValue(editor)
    const wrapper = mount(host)
    await flushPromises()
    expect(http.GET).toHaveBeenCalledExactlyOnceWith('/sys/blog/edit/pull/echo?blogId=42')
    expect(apply).toHaveBeenCalledWith(editor)
    expect(wrapper.vm.takeTicket()).toBeUndefined()
    wrapper.unmount()
  })

  it('does not issue another protected request when session refresh is unavailable', async () => {
    http.POST.mockRejectedValue(
      Object.assign(new AxiosError('temporarily unavailable'), {
        config: { url: '/token/refresh' },
        response: { status: 503 }
      })
    )
    const wrapper = mount(host)
    await flushPromises()
    expect(wrapper.vm.failed).toBe(true)
    expect(http.GET).not.toHaveBeenCalled()
    expect(apply).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('allows draft recovery after a ticket failure and leaves retries to the editor', async () => {
    http.POST.mockRejectedValue(new Error('sync unavailable'))
    http.GET.mockResolvedValue(editor)
    const wrapper = mount(host)
    await flushPromises()
    expect(apply).toHaveBeenCalledWith(editor)
    expect(() => wrapper.vm.takeTicket()).toThrow('sync unavailable')
    expect(wrapper.vm.takeTicket()).toBeUndefined()
    expect(http.POST).toHaveBeenCalledOnce()
    wrapper.unmount()
  })
})
