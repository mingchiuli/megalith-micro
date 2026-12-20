import type { BlogDesc } from '@/type/entity'

export interface FeedSnapshot {
  cards: BlogDesc[]
  page: number
  cursor?: string
  hasMore: boolean
}

// One short-lived list and one reading offset per tab, never article bodies.
export const blogsStore = defineStore('blogsPageStore', () => {
  let lastRead: { id: string; top: number } | undefined
  const rememberReading = (id: string, top: number) => {
    lastRead = { id, top }
  }
  const readingPosition = (id: string) => (lastRead?.id === id ? lastRead.top : undefined)
  let previous: { path: string; position: number; expires: number; feed: FeedSnapshot } | undefined
  const remember = (path: string, position: number, feed: FeedSnapshot) => {
    previous = { path, position, feed, expires: Date.now() + 5 * 60_000 }
  }
  const take = (path: string, position: number) => {
    const entry = previous
    previous = undefined
    if (entry && entry.path === path && entry.position === position && entry.expires > Date.now())
      return entry.feed
  }
  const clear = () => {
    lastRead = undefined
    previous = undefined
  }
  return { remember, take, clear, rememberReading, readingPosition }
})
