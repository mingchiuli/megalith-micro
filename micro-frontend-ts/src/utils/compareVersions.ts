import type { DiffLine } from './versionDiff'

export const compareVersions = async (before: string, after: string, signal: AbortSignal) => {
  const size = before.length + after.length
  if (size > 2_000_000) return null
  if (size < 32_768 && (before + after).split('\n', 201).length <= 200) {
    const { computeDiff } = await import('./versionDiff')
    return signal.aborted ? null : computeDiff(before, after)
  }
  if (signal.aborted || typeof Worker === 'undefined') return null

  return new Promise<DiffLine[] | null>((resolve) => {
    const worker = new Worker(new URL('./versionDiff.worker.ts', import.meta.url), {
      type: 'module'
    })
    const stop = () => finish(null)
    const finish = (rows: DiffLine[] | null) => {
      signal.removeEventListener('abort', stop)
      globalThis.clearTimeout(timer)
      worker.terminate()
      resolve(rows)
    }
    // Includes worker startup and tokenization, which the diff timeout doesn't cover.
    const timer = globalThis.setTimeout(stop, 5000)
    signal.addEventListener('abort', stop)
    worker.onerror = stop
    worker.onmessageerror = stop
    worker.onmessage = ({ data }: MessageEvent<DiffLine[] | null>) => finish(data)
    worker.postMessage([before, after])
  }).catch(() => null)
}
