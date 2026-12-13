import { afterEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import ElementPlus, { ElInput, ElInputNumber } from 'element-plus'
import { ButtonAuth } from '@/type/entity'
import ServicesView from '@/views/sys/ServicesView.vue'

const api = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn() }))
vi.mock('@/http/http', () => ({ useHttp: () => api }))
vi.mock('@/utils/permissions', () => ({
  checkButtonAuth: () => true,
  getButtonType: () => '',
  getButtonTitle: (name: string) => name
}))

enableAutoUnmount(afterEach)

describe('service directory', () => {
  it('validates, saves a copy of an existing row and confirms deletion by ID', async () => {
    const service = { id: 8, name: 'example', host: 'example.svc.chiu.wiki', port: 9000 }
    api.GET.mockResolvedValue([service])
    const wrapper = mount(ServicesView, {
      attachTo: document.body,
      global: {
        plugins: [createPinia(), ElementPlus],
        stubs: { ElDialog: { template: '<div><slot /></div>' } }
      }
    })
    const click = async (auth: ButtonAuth) => {
      await wrapper
        .findAll('button')
        .find((button) => button.text() === auth)!
        .trigger('click')
      await flushPromises()
    }
    await flushPromises()
    await click(ButtonAuth.SYS_SERVICE_CREATE)
    await click(ButtonAuth.SYS_SERVICE_SAVE)
    expect(api.POST).not.toHaveBeenCalled()
    await click(ButtonAuth.SYS_SERVICE_EDIT)
    await wrapper.findAllComponents(ElInput)[0]!.get('input').setValue('renamed')
    wrapper.getComponent(ElInputNumber).vm.$emit('update:modelValue', 9100)
    await click(ButtonAuth.SYS_SERVICE_SAVE)
    expect(service.name).toBe('example')
    expect(api.POST).toHaveBeenCalledWith('/sys/service/save', {
      ...service,
      name: 'renamed',
      port: 9100
    })
    await click(ButtonAuth.SYS_SERVICE_DELETE)
    expect(api.POST).toHaveBeenCalledTimes(1)
    await vi.waitFor(() => {
      const confirm = document.querySelector<HTMLButtonElement>(
        '.el-popconfirm .el-button--primary'
      )
      expect(confirm).not.toBeNull()
      confirm!.click()
    })
    await flushPromises()
    expect(api.POST).toHaveBeenCalledWith('/sys/service/delete/8', null)
    expect(api.GET).toHaveBeenCalledTimes(3)
  })
})
