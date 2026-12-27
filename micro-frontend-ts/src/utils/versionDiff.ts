import { diffLines } from 'diff'

export type DiffLine = { text: string; kind: 'added' | 'removed' | 'same' }

export const computeDiff = (before: string, after: string): DiffLine[] | null => {
  const changes = diffLines(before, after, { timeout: 1200, maxEditLength: 5000 })
  if (!changes) return null
  const rows: DiffLine[] = []
  for (const change of changes) {
    if (rows.length + change.count > 50_000) return null
    const kind = change.removed ? 'removed' : change.added ? 'added' : 'same'
    for (const text of change.value.replace(/\n$/, '').split('\n')) {
      rows.push({ text, kind })
    }
  }
  return rows
}
