import { RoutesEnum, type Menu, type MenuNode } from '@/type/entity'

// Navigation rows have scalar fields and one optional nested children array.
export const diff = <T extends object>(oldArr: T[], newArr: T[]): boolean => {
  if (oldArr === newArr) return false
  if (oldArr.length !== newArr.length) return true
  return newArr.some((row, index) => {
    const previous = oldArr[index]!
    if (row === previous) return false
    const keys = Object.keys(row) as (keyof T)[]
    if (keys.length !== Object.keys(previous).length) return true
    return keys.some((key) => {
      if (!Object.hasOwn(previous, key)) return true
      const before = previous[key]
      const after = row[key]
      return key === 'children' && Array.isArray(before) && Array.isArray(after)
        ? diff(before, after)
        : before !== after
    })
  })
}

export const findMenuByPath = (menus: MenuNode[], path: string): Menu | undefined => {
  for (const node of menus) {
    if (node.type === RoutesEnum.BUTTON) continue
    if (node.url === path) {
      return node
    }
    const item = findMenuByPath(node.children, path)
    if (item) {
      return item
    }
  }
}

export const cleanJsonResponse = (response: string): string => {
  let cleaned = response
    .replace(/```json\n?/g, '')
    .replace(/```\n?/g, '')
    .trim()

  if (!cleaned.startsWith('{')) {
    const start = cleaned.indexOf('{')
    if (start !== -1) {
      cleaned = cleaned.slice(start)
    }
  }

  if (!cleaned.endsWith('}')) {
    const end = cleaned.lastIndexOf('}')
    if (end !== -1) {
      cleaned = cleaned.slice(0, end + 1)
    }
  }

  return cleaned
}
