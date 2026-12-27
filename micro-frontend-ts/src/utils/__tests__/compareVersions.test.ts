import { afterEach, describe, expect, it, vi } from 'vitest'
import { compareVersions } from '../compareVersions'

describe('version comparisons', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('keeps unchanged lines once and distinguishes empty lines', async () => {
    expect(
      await compareVersions('same\n\nold', 'same\n\nnew', new AbortController().signal)
    ).toEqual([
      { kind: 'same', text: 'same' },
      { kind: 'same', text: '' },
      { kind: 'removed', text: 'old' },
      { kind: 'added', text: 'new' }
    ])
  })

  it('terminates a large comparison when the dialog closes', async () => {
    const terminate = vi.fn()
    const postMessage = vi.fn()
    vi.stubGlobal(
      'Worker',
      class {
        terminate = terminate
        postMessage = postMessage
      }
    )
    const controller = new AbortController()
    const text = 'line\n'.repeat(500)
    const result = compareVersions(text, '', controller.signal)
    expect(postMessage).toHaveBeenCalledWith([text, ''])
    controller.abort()
    expect(await result).toBeNull()
    expect(terminate).toHaveBeenCalledOnce()
  })

  it('falls back to original text rather than blocking when workers are unavailable', async () => {
    vi.stubGlobal('Worker', undefined)
    expect(await compareVersions('a\n'.repeat(1000), 'b', new AbortController().signal)).toBeNull()
  })
})
