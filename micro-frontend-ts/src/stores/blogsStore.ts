import type { BlogDesc, SearchPage } from '@/type/entity'

export interface FeedSnapshot {
  cards: BlogDesc[]
  page: number
  cursor?: string
  hasMore: boolean
}

export interface FirstPageSearch {
  term: string
  controller: AbortController
  result: Promise<SearchPage<BlogDesc>>
  expires: number
}

// One short-lived list and one reading offset per tab, never article bodies.
export const blogsStore = defineStore('blogsPageStore', () => {
  // Hand the submitted request to the next route only. Never serialize it into SSR state.
  let submitted: FirstPageSearch | undefined
  const submitSearch = (request: FirstPageSearch) => {
    submitted?.controller.abort()
    submitted = request
  }
  const takeSearch = (term: string) => {
    const request = submitted
    submitted = undefined
    if (request?.term === term && request.expires > Date.now()) return request
    request?.controller.abort()
  }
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
    submitted?.controller.abort()
    submitted = undefined
    lastRead = undefined
    previous = undefined
  }
  return { submitSearch, takeSearch, remember, take, clear, rememberReading, readingPosition }
})
