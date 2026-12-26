import type { TagProps } from 'element-plus'
import type { EditForm, SensitiveContentItem } from '@/type/entity'
import { SensitiveType } from '@/type/entity'

export const findOccurrences = (text: string, selection: string): SensitiveContentItem[] => {
  const items: SensitiveContentItem[] = []
  if (!selection) return items
  for (
    let start = text.indexOf(selection);
    start !== -1;
    start = text.indexOf(selection, start + selection.length)
  ) {
    const end = start + selection.length
    items.push({
      startIndex: start,
      endIndex: end,
      content: selection,
      startContent: text.slice(Math.max(0, start - 5), start),
      endContent: text.slice(end, end + 5)
    })
  }
  return items
}

export const getSensitiveTagType = (type: SensitiveType): TagProps['type'] => {
  if (type === SensitiveType.TITLE) return 'success'
  if (type === SensitiveType.DESCRIPTION) return 'primary'
  return 'warning'
}

export const getSensitiveText = (type: SensitiveType, form: EditForm): string => {
  if (type === SensitiveType.TITLE) return form.title ?? ''
  if (type === SensitiveType.DESCRIPTION) return form.description ?? ''
  return form.content ?? ''
}
