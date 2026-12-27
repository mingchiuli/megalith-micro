import { afterEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import {
  createEditorDraftId,
  createEditorMetadataDraftKey,
  createEditorYjsPersistenceKey,
  readPersistedYjsDraft,
  toEditorMetadataDraft
} from '@/config/editorDraft'
import { Status, SensitiveType, type EditForm } from '@/type/entity'

describe('editorDraft', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('skips missing recovery databases without opening them', async () => {
    const open = vi.fn()
    vi.stubGlobal('indexedDB', { databases: async () => [], open })
    expect(await readPersistedYjsDraft('absent')).toBe('')
    expect(open).not.toHaveBeenCalled()
  })

  it('replays a legacy log read-only without attaching a writer', async () => {
    const doc = new Y.Doc()
    doc.getText().insert(0, 'retained')
    const close = vi.fn()
    const tx = {
      oncomplete: () => {},
      objectStore: () => ({ getAll: () => ({ result: [Y.encodeStateAsUpdate(doc)] }) })
    }
    const transaction = vi.fn(() => tx)
    const request = { result: { transaction, close }, onsuccess: () => {} }
    vi.stubGlobal('indexedDB', {
      open: () => {
        queueMicrotask(() => {
          request.onsuccess()
          tx.oncomplete()
        })
        return request
      }
    })
    expect(await readPersistedYjsDraft('legacy')).toBe('retained')
    expect(transaction).toHaveBeenCalledExactlyOnceWith('updates', 'readonly')
    expect(close).toHaveBeenCalledOnce()
    doc.destroy()
  })

  it('isolates new and existing drafts by user and blog', () => {
    expect(createEditorDraftId(7, undefined, 'epoch')).toBe('7:new:epoch')
    expect(createEditorDraftId(7, '42', 'epoch')).toBe('7:42:epoch')
    expect(createEditorMetadataDraftKey(7, '42', 'epoch')).toBe(
      'megalith:editor:metadata:v2:7:42:epoch'
    )
    expect(createEditorYjsPersistenceKey(7, '42', 'epoch')).toBe(
      'megalith:editor:yjs:v2:7:42:epoch'
    )
    expect(createEditorYjsPersistenceKey(8, '42', 'epoch')).not.toBe(
      createEditorYjsPersistenceKey(7, '42', 'epoch')
    )
  })

  it('serializes only editable metadata and clones sensitive ranges', () => {
    vi.setSystemTime(new Date('2026-08-26T00:00:00.000Z'))
    const form: Pick<
      EditForm,
      'title' | 'description' | 'status' | 'link' | 'sensitiveContentList'
    > = {
      title: 'Draft title',
      description: 'Draft description',
      status: Status.SENSITIVE_FILTER,
      link: 'cover.webp',
      sensitiveContentList: [{ startIndex: 1, endIndex: 3, type: SensitiveType.CONTENT }]
    }

    const draft = toEditorMetadataDraft('draft-key', form)

    expect(draft).toEqual({
      key: 'draft-key',
      title: 'Draft title',
      description: 'Draft description',
      status: Status.SENSITIVE_FILTER,
      link: 'cover.webp',
      sensitiveContentList: [{ startIndex: 1, endIndex: 3, type: SensitiveType.CONTENT }],
      updatedAt: new Date('2026-08-26T00:00:00.000Z').getTime()
    })
    expect(draft.sensitiveContentList).not.toBe(form.sensitiveContentList)
    vi.useRealTimers()
  })
})
