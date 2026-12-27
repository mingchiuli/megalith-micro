import type { EditForm, SensitiveItem, Status } from '@/type/entity'

const EDITOR_DRAFT_VERSION = 2
const EDITOR_DRAFT_DATABASE = 'megalith-editor-drafts-v1'
const EDITOR_DRAFT_STORE = 'metadata'

export type EditorMetadataDraft = {
  key: string
  title: string
  description: string
  status: Status
  link: string
  sensitiveContentList: SensitiveItem[]
  content?: string
  updatedAt: number
}

const hasIndexedDb = () => typeof indexedDB !== 'undefined'

let databasePromise: Promise<IDBDatabase> | undefined

const openDatabase = (): Promise<IDBDatabase> => {
  if (!hasIndexedDb()) return Promise.reject(new Error('IndexedDB is unavailable'))
  if (databasePromise) return databasePromise

  const pending = new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open(EDITOR_DRAFT_DATABASE, EDITOR_DRAFT_VERSION)
    request.onupgradeneeded = () => {
      if (!request.result.objectStoreNames.contains(EDITOR_DRAFT_STORE)) {
        request.result.createObjectStore(EDITOR_DRAFT_STORE, { keyPath: 'key' })
      }
    }
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(request.error ?? new Error('Failed to open IndexedDB'))
    request.onblocked = () => reject(new Error('IndexedDB is blocked'))
  })
  pending.catch(() => {
    databasePromise = undefined
  })
  databasePromise = pending

  return pending
}

const draftTransaction = async <T>(
  mode: IDBTransactionMode,
  operation: (store: IDBObjectStore) => IDBRequest<T>
) => {
  const database = await openDatabase()
  const transaction = database.transaction(EDITOR_DRAFT_STORE, mode)
  return new Promise<T>((resolve, reject) => {
    let result: T
    const request = operation(transaction.objectStore(EDITOR_DRAFT_STORE))
    request.onsuccess = () => {
      result = request.result
    }
    request.onerror = () => reject(request.error ?? new Error('IndexedDB request failed'))
    transaction.oncomplete = () => resolve(result)
    transaction.onerror = () =>
      reject(transaction.error ?? new Error('IndexedDB transaction failed'))
    transaction.onabort = () =>
      reject(transaction.error ?? new Error('IndexedDB transaction aborted'))
  })
}

export const createEditorDraftId = (userId: number, blogId?: string, epoch = 'unbound') =>
  `${userId}:${blogId || 'new'}:${epoch}`

export const createEditorYjsPersistenceKey = (userId: number, blogId?: string, epoch?: string) =>
  `megalith:editor:yjs:v${EDITOR_DRAFT_VERSION}:${createEditorDraftId(userId, blogId, epoch)}`

export const createEditorMetadataDraftKey = (userId: number, blogId?: string, epoch?: string) =>
  `megalith:editor:metadata:v${EDITOR_DRAFT_VERSION}:${createEditorDraftId(userId, blogId, epoch)}`

export const toEditorMetadataDraft = (
  key: string,
  form: Pick<EditForm, 'title' | 'description' | 'status' | 'link' | 'sensitiveContentList'>
) => ({
  key,
  title: form.title,
  description: form.description,
  status: form.status,
  link: form.link,
  sensitiveContentList: form.sensitiveContentList.map((item) => ({ ...item })),
  updatedAt: Date.now()
})

export const loadEditorMetadataDraft = (key: string) =>
  draftTransaction<EditorMetadataDraft | undefined>('readonly', (store) => store.get(key))

export const saveEditorMetadataDraft = (draft: EditorMetadataDraft) =>
  draftTransaction('readwrite', (store) => store.put(draft))

export const clearEditorMetadataDraft = (key: string) =>
  draftTransaction('readwrite', (store) => store.delete(key))

export const loadEditorRecoveryDrafts = async (
  userId: number,
  blogId: string,
  currentKey: string
) => {
  const prefix = `megalith:editor:metadata:v2:${userId}:${blogId}:`
  const [drafts, legacy] = await Promise.all([
    draftTransaction<EditorMetadataDraft[]>('readonly', (store) =>
      store.getAll(IDBKeyRange.bound(prefix, `${prefix}\uffff`))
    ),
    loadEditorMetadataDraft(`megalith:editor:metadata:v1:${userId}:${blogId}`)
  ])
  if (legacy) drafts.push(legacy)
  return drafts.filter((draft) => draft.key !== currentKey)
}

// y-indexeddb writes the current state during initialization. Recovery must
// only replay its "updates" log, never attach a live persistence provider.
export const readPersistedYjsDraft = async (key: string): Promise<string> => {
  if (!hasIndexedDb()) return ''
  if (indexedDB.databases && !(await indexedDB.databases()).some((db) => db.name === key)) return ''
  const updates = await new Promise<Uint8Array[]>((resolve, reject) => {
    const request = indexedDB.open(key)
    let missing = false
    // Also handles browsers without databases() and concurrent deletion.
    request.onupgradeneeded = () => {
      missing = true
      request.transaction?.abort()
    }
    request.onerror = () => (missing ? resolve([]) : reject(request.error))
    request.onblocked = () => reject(new Error('Recovery database is blocked'))
    request.onsuccess = () => {
      const db = request.result
      try {
        const tx = db.transaction('updates', 'readonly')
        const rows = tx.objectStore('updates').getAll()
        tx.oncomplete = () => resolve(rows.result)
        tx.onabort = () => reject(tx.error)
      } catch (error) {
        reject(error)
      } finally {
        db.close()
      }
    }
  })
  if (!updates.length) return ''
  const Y = await import('yjs')
  const doc = new Y.Doc()
  try {
    for (const update of updates) Y.applyUpdate(doc, update)
    return doc.getText().toString()
  } finally {
    doc.destroy()
  }
}
