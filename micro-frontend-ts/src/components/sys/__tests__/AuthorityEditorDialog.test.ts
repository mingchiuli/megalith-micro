import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, reactive } from 'vue'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { ElFormItem, ElOption, ElSelect } from 'element-plus'
import { AuthStatus, Status } from '@/type/entity'
import AuthorityEditorDialog from '@/components/sys/AuthorityEditorDialog.vue'

vi.mock('@/utils/permissions', () => ({
  checkButtonAuth: () => true,
  getButtonTitle: () => 'Save',
  getButtonType: () => 'primary'
}))

enableAutoUnmount(afterEach)

const mountDialog = (serviceId?: number) => {
  const form = reactive({
    id: 1,
    code: 'blog-read',
    remark: 'Read blog',
    protocol: 'http',
    methodType: 'GET',
    routePattern: '/public/blog/info/*',
    serviceId,
    status: Status.NORMAL,
    type: AuthStatus.NEED_AUTH
  })
  const services = [
    { id: 12, name: 'reports', host: 'reports.test', port: 9001 },
    { id: 34, name: 'sync', host: 'sync.test', port: 9100 }
  ]
  const props = reactive({ visible: true, form, rules: {}, services })
  const Host = defineComponent({
    setup: () => () => h(AuthorityEditorDialog, props)
  })
  const wrapper = mount(Host, {
    global: {
      stubs: { ElDialog: { template: '<div><slot /><slot name="footer" /></div>' } }
    }
  })
  const field = (prop: string) =>
    wrapper.findAllComponents(ElFormItem).find((item) => item.props('prop') === prop)!
  const setVisible = async (visible: boolean) => {
    props.visible = visible
    await nextTick()
  }
  const selectService = async (id: number) => {
    const select = field('serviceId').getComponent(ElSelect)
    await select.get('.el-select__wrapper').trigger('click')
    const option = select.findAllComponents(ElOption).find((item) => item.props('value') === id)!
    await option.trigger('click')
    await flushPromises()
  }
  const selectProtocol = async (protocol: string) => {
    const select = field('protocol').getComponent(ElSelect)
    await select.get('.el-select__wrapper').trigger('click')
    const option = select
      .findAllComponents(ElOption)
      .find((item) => item.props('value') === protocol)!
    await option.trigger('click')
    await flushPromises()
  }

  return { form, field, setVisible, selectProtocol, selectService, wrapper }
}

describe('authority service selection', () => {
  it('uses the supplied directory and never offers a per-route port override', async () => {
    const { form, field, selectService } = mountDialog()

    await selectService(12)
    expect(form.serviceId).toBe(12)
    expect(field('servicePort')).toBeUndefined()
    expect(form.protocol).toBe('http')
    expect(form.methodType).toBe('GET')
    expect(form.routePattern).toBe('/public/blog/info/*')
  })

  it('reflects the next edited route when reopened', async () => {
    const { form, field, setVisible } = mountDialog(12)
    await setVisible(false)
    form.serviceId = 34
    await setVisible(true)
    expect(field('serviceId').getComponent(ElSelect).props('modelValue')).toBe(34)
  })

  it('emits the selected protocol when saving', async () => {
    const { form, selectProtocol, selectService, wrapper } = mountDialog()
    await selectService(34)
    form.protocol = ''
    await selectProtocol('ws')

    const save = wrapper.findAll('button').find((button) => button.text() === 'Save')!
    await save.trigger('click')
    await flushPromises()

    expect(wrapper.findComponent(AuthorityEditorDialog).emitted('save')?.[0]?.[0]).toEqual({
      id: 1,
      code: 'blog-read',
      remark: 'Read blog',
      protocol: 'ws',
      methodType: 'GET',
      routePattern: '/public/blog/info/*',
      serviceId: 34,
      status: Status.NORMAL,
      type: AuthStatus.NEED_AUTH
    })
  })
})
