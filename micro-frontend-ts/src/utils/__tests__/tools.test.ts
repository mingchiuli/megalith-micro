import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { buttonStore } from '@/stores'
import { RoutesEnum, RoutesStatus, type Button, type Menu, type MenuNode } from '@/type/entity'
import { cleanJsonResponse, diff, findMenuByPath } from '@/utils/common'
import MarkdownPreview from '@/components/MarkdownPreview.vue'
import { findOccurrences } from '@/utils/sensitive'
import { checkButtonAuth, getButtonTitle, getButtonType } from '@/utils/permissions'

const menuNode = (overrides: Partial<Menu> = {}): Menu => ({
  id: 1,
  parentId: 0,
  title: 'Menu',
  name: 'Menu',
  icon: '',
  orderNum: 0,
  status: RoutesStatus.NORMAL,
  type: RoutesEnum.MENU,
  url: '/menu',
  component: 'MenuView',
  children: [],
  ...overrides
})

const buttonNode = (overrides: Partial<Button> = {}): Button => ({
  id: 10,
  parentId: 1,
  title: 'Button',
  name: 'Button',
  icon: '',
  orderNum: 0,
  status: RoutesStatus.NORMAL,
  type: RoutesEnum.BUTTON,
  ...overrides
})

describe('frontend utilities', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
  })

  describe('render', () => {
    it('将 markdown 渲染为 HTML', () => {
      const view = mount(MarkdownPreview, { props: { content: '# Title\n\nhello' } })
      expect(view.get('h1').text()).toContain('Title')
      expect(view.get('p').text()).toBe('hello')
      view.unmount()
    })

    it('支持 fenced code 高亮', async () => {
      const view = mount(MarkdownPreview, { props: { content: '```js\nconst a = 1\n```' } })
      await vi.waitFor(() => expect(view.get('pre code .hljs-keyword').text()).toBe('const'))
      view.unmount()
    })
  })

  it('matches literal sensitive text and preserves UTF-16 offsets and preview context', () => {
    expect(findOccurrences('😀a+ba+b', 'a+b')).toEqual([
      { startIndex: 2, endIndex: 5, content: 'a+b', startContent: '😀', endContent: 'a+b' },
      { startIndex: 5, endIndex: 8, content: 'a+b', startContent: '😀a+b', endContent: '' }
    ])
    expect(findOccurrences('text', '')).toEqual([])
    expect(findOccurrences('text', 'absent')).toEqual([])
  })

  describe('diff', () => {
    it('detects removed fields and ignores object key order', () => {
      expect(diff<{ a: number; b?: number }>([{ a: 1, b: 2 }], [{ a: 1 }])).toBe(true)
      expect(diff([{ a: 1, b: 2 }], [{ b: 2, a: 1 }])).toBe(false)
    })

    it('长度不一致返回 true', () => {
      expect(diff([{ a: 1 }], [{ a: 1 }, { a: 2 }])).toBe(true)
    })

    it('完全相同返回 false', () => {
      expect(diff([{ a: 1, b: 2 }], [{ a: 1, b: 2 }])).toBe(false)
    })

    it('字段值不同返回 true', () => {
      expect(diff([{ a: 1 }], [{ a: 2 }])).toBe(true)
    })

    it('递归比较 children', () => {
      const oldArr = [{ a: 1, children: [{ a: 1 }] }]
      const newArr = [{ a: 1, children: [{ a: 2 }] }]
      expect(diff(oldArr, newArr)).toBe(true)
    })
  })

  describe('findMenuByPath', () => {
    const tree: MenuNode[] = [
      menuNode({
        id: 1,
        url: '/a',
        name: 'A',
        children: [menuNode({ id: 2, parentId: 1, url: '/a/b', name: 'AB' })]
      }),
      menuNode({ id: 3, url: '/c', name: 'C' })
    ]

    it('命中顶层节点', () => {
      expect(findMenuByPath(tree, '/c')?.name).toBe('C')
    })

    it('命中嵌套节点', () => {
      expect(findMenuByPath(tree, '/a/b')?.name).toBe('AB')
    })

    it('未命中返回 undefined', () => {
      expect(findMenuByPath(tree, '/none')).toBeUndefined()
    })

    it('忽略按钮节点', () => {
      const menuTree: MenuNode[] = [
        menuNode({
          url: '/system',
          name: 'System',
          type: RoutesEnum.CATALOGUE,
          children: [buttonNode({ url: '/system/save', name: 'Save' })]
        })
      ]

      expect(findMenuByPath(menuTree, '/system/save')).toBeUndefined()
    })
  })

  describe('cleanJsonResponse', () => {
    it('剥离 fenced code 标记并裁剪到大括号边界', () => {
      const raw = '```json\n  {"a":1, "b":2}  \n```'
      expect(cleanJsonResponse(raw)).toBe('{"a":1, "b":2}')
    })

    it('丢弃首个 { 之前与最后一个 } 之后的噪声', () => {
      expect(cleanJsonResponse('noise{"x":1}tail')).toBe('{"x":1}')
    })
  })

  describe('button helpers', () => {
    const seed = (list: Partial<Button>[]) => {
      buttonStore().buttonList = list as Button[]
    }

    it('checkButtonAuth 按 name 命中', () => {
      seed([{ name: 'save', title: 'Save', icon: 'primary' }])
      expect(checkButtonAuth('save')).toBe(true)
      expect(checkButtonAuth('delete')).toBe(false)
    })

    it('getButtonType 返回 icon 字段', () => {
      seed([{ name: 'del', title: 'Del', icon: 'danger' }])
      expect(getButtonType('del')).toBe('danger')
    })

    it('getButtonTitle 返回 title 字段', () => {
      seed([{ name: 'edit', title: '编辑', icon: 'primary' }])
      expect(getButtonTitle('edit')).toBe('编辑')
    })
  })
})
