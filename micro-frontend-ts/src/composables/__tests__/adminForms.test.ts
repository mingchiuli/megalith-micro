import { mount } from '@vue/test-utils'
import { defineComponent } from 'vue'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { useTableDelete } from '../admin/useTableDelete'
import { useUserEditor } from '../admin/useUserEditor'

const post = vi.hoisted(() => vi.fn())
vi.mock('@/http/http', () => ({ useHttp: () => ({ POST: post }) }))
vi.mock('element-plus', async (importOriginal) => ({
  ...(await importOriginal<typeof import('element-plus')>()),
  ElNotification: vi.fn()
}))

const setup = () => {
  const refresh = vi.fn().mockResolvedValue(undefined)
  let actions!: ReturnType<typeof useTableDelete>
  let editor!: ReturnType<typeof useUserEditor>
  const wrapper = mount(
    defineComponent({
      setup() {
        actions = useTableDelete('/sys/user/delete', refresh)
        editor = useUserEditor()
        return () => null
      }
    })
  )
  return { actions, editor, refresh, wrapper }
}

describe('admin forms', () => {
  afterEach(() => post.mockReset())

  it('submits only the requested IDs and ignores empty or duplicate confirmations', async () => {
    const { actions, refresh, wrapper } = setup()
    await actions.remove('selected')
    expect(post).not.toHaveBeenCalled()
    actions.selectRows([{ id: 2 }, { id: 5 }])
    const pending = Promise.withResolvers<null>()
    post.mockReturnValueOnce(pending.promise)
    const first = actions.remove('selected')
    await actions.remove(7)
    expect(post).toHaveBeenCalledExactlyOnceWith('/sys/user/delete', [2, 5])
    expect(actions.deleting.value).toBe(true)
    pending.resolve(null)
    await first
    expect(actions.selectedIds.value).toEqual([])
    expect(refresh).toHaveBeenCalledOnce()
    await actions.remove(7)
    expect(post).toHaveBeenLastCalledWith('/sys/user/delete', [7])
    wrapper.unmount()
  })

  it('keeps the selection on a rejected delete and releases the busy flag', async () => {
    const { actions, refresh, wrapper } = setup()
    actions.selectRows([{ id: 4 }])
    post.mockRejectedValueOnce(new Error('conflict'))
    await expect(actions.remove('selected')).rejects.toThrow('conflict')
    expect(actions.deleting.value).toBe(false)
    expect(actions.selectedIds.value).toEqual([4])
    expect(refresh).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('requires a nonblank password only on create and resets prior roles and password', () => {
    const { editor, wrapper } = setup()
    editor.form.id = 5
    editor.form.password = 'fixture'
    editor.form.roles.push('writer')
    expect(editor.formRules.value.password).toEqual([])
    editor.clearForm()
    expect(editor.form.password).toBe('')
    expect(editor.form.roles).toEqual([])
    expect(editor.formRules.value.password).toMatchObject({ required: true, whitespace: true })
    wrapper.unmount()
  })
})
