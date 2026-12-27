import type { GenerateRequest, GenerateResponse } from 'ollama/browser'
import { API_CONFIG } from '@/config/apiConfig'

export type GenerateChunk = Partial<GenerateResponse> &
  Pick<GenerateResponse, 'model' | 'done'> & {
    // Image models add progress data that is not yet included in ollama-js types.
    image?: string
    completed?: number
    total?: number
  }

export const generate = async (
  request: GenerateRequest & { stream: true },
  signal: AbortSignal
): Promise<AsyncIterable<GenerateChunk>> => {
  const { Ollama } = await import('ollama/browser')
  signal.throwIfAborted()
  // Scope cancellation to this workflow, including the wait for response headers.
  const client = new Ollama({
    host: API_CONFIG.AI_BASE_URL,
    fetch: Object.assign(
      (input: RequestInfo | URL, init?: RequestInit) => fetch(input, { ...init, signal }),
      globalThis.fetch
    )
  })
  return client.generate(request)
}
