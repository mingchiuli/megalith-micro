import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import DiscussItem from '@/components/DiscussItem.vue'
import { themeStore } from '@/stores'

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

const mountComments = () => {
  const pinia = createPinia()

  const wrapper = mount(DiscussItem, {
    attachTo: document.body,
    global: { plugins: [pinia, ElementPlus] }
  })
  return { wrapper, theme: themeStore(pinia) }
}

describe('DiscussItem', () => {
  it('waits for proximity and mounts just the selected provider once', async () => {
    let visible!: IntersectionObserverCallback
    const disconnect = vi.fn()
    vi.stubGlobal(
      'IntersectionObserver',
      class {
        constructor(callback: IntersectionObserverCallback) {
          visible = callback
        }
        observe() {}
        disconnect = disconnect
      }
    )
    const { wrapper } = mountComments()
    await nextTick()
    expect(wrapper.findAll('script')).toHaveLength(0)
    visible([{ isIntersecting: true } as IntersectionObserverEntry], {} as IntersectionObserver)
    await nextTick()
    expect(wrapper.get('#disqus_thread script').attributes('src')).toContain('disqus.com/embed.js')
    expect(wrapper.find('#giscus_thread script').exists()).toBe(false)
    const tabs = wrapper.findAll('[role=tab]')
    await tabs[1]!.trigger('click')
    await tabs[0]!.trigger('click')
    expect(wrapper.findAll('script')).toHaveLength(2)
    expect(disconnect).toHaveBeenCalled()
    wrapper.unmount()
  })
  it('initializes Giscus with the current theme and sends live configuration updates', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { wrapper, theme } = mountComments()
    wrapper.vm.$i18n.locale = 'en-US'
    theme.isDark = true
    await wrapper.findAll('[role=tab]')[1]!.trigger('click')
    const script = wrapper.get('#giscus_thread script')
    expect(script.attributes('data-theme')).toBe('dark')
    expect(script.attributes('data-lang')).toBe('en')
    const frame = document.createElement('iframe')
    vi.spyOn(wrapper.get('#giscus_thread').element, 'querySelector').mockReturnValue(frame)
    const post = vi.fn()
    Object.defineProperty(frame, 'contentWindow', { value: { postMessage: post } })
    wrapper.vm.$i18n.locale = 'zh-CN'
    theme.isDark = false
    await nextTick()
    expect(post).toHaveBeenCalledWith(
      { giscus: { setConfig: { theme: 'light', lang: 'zh-CN' } } },
      'https://giscus.app'
    )
    wrapper.unmount()
  })
  it('offers a retry after a script load error', async () => {
    vi.stubGlobal('IntersectionObserver', undefined)
    const { wrapper } = mountComments()
    await nextTick()
    await wrapper.get('script').trigger('error')
    expect(wrapper.find('script').exists()).toBe(false)
    await wrapper.get('[role=status] button').trigger('click')
    expect(wrapper.findAll('script')).toHaveLength(1)
    wrapper.unmount()
  })
})
