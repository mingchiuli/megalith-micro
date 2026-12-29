import { onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import { isAxiosError } from 'axios'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import { useHttp } from '@/http/http'
import type { BlogEdit, CollaborationTicket } from '@/type/entity'

type EditorBootstrap = { editor: BlogEdit; collaboration: CollaborationTicket }

// Keep the lease local to this mounted editor, out of SSR, Pinia and draft persistence.
export const useEditorBootstrap = (
  id: Readonly<Ref<string | undefined>>,
  apply: (editor: BlogEdit) => void
) => {
  const { GET, POST } = useHttp()
  const loading = ref(true)
  const failed = ref(false)
  let disposed = false
  let created: EditorBootstrap | undefined
  let initial: { ticket: CollaborationTicket } | { error: unknown } | undefined

  const allocateDraft = async () => {
    const url = buildQueryUrl(API_ENDPOINTS.BLOG_ADMIN.CREATE_DRAFT_BLOG, { bootstrap: true })
    const result = await POST<EditorBootstrap | { id: number }>(url, {})
    if (!('editor' in result)) return result
    if (!disposed) created = result
    return { id: result.editor.id }
  }

  const takeTicket = () => {
    const result = initial
    initial = undefined
    if (!result) return
    if ('error' in result) throw result.error
    if (result.ticket.expiresAt > Date.now() + 15_000) return result.ticket
  }

  const open = async (blogId: string) => {
    // Only consume the allocation once and after its ID is in the URL.
    const allocated = created
    created = undefined
    if (allocated && String(allocated.editor.id) === blogId) return allocated
    try {
      const url = buildQueryUrl(API_ENDPOINTS.COLLABORATION.TICKET, { blogId, bootstrap: true })
      return await POST<EditorBootstrap | CollaborationTicket>(url, {})
    } catch (error) {
      if (
        isAxiosError(error) &&
        (error.config?.url === API_ENDPOINTS.AUTH.TOKEN_REFRESH ||
          error.response?.status === 401 ||
          error.response?.status === 403)
      )
        throw error
      // Let the editor's normal retry and authorization handling own a failed ticket.
      initial = { error }
    }
  }

  const load = async () => {
    const blogId = id.value
    if (!blogId || disposed) return
    loading.value = true
    failed.value = false
    initial = undefined
    try {
      const opened = await open(blogId)
      if (disposed) return
      if (opened && 'editor' in opened) {
        initial = { ticket: opened.collaboration }
        apply(opened.editor)
      } else {
        // A legacy Base may return a ticket only. Fetch the independently authorized editor.
        if (opened) initial = { ticket: opened }
        const editor = await GET<BlogEdit>(
          buildQueryUrl(API_ENDPOINTS.BLOG_ADMIN.EDIT_PULL_ECHO, { blogId })
        )
        if (!disposed) apply(editor)
      }
    } catch {
      initial = undefined
      failed.value = true
    } finally {
      loading.value = false
    }
  }
  onMounted(() => {
    if (id.value) void load()
    else watch(id, load, { once: true })
  })
  onBeforeUnmount(() => {
    disposed = true
    created = undefined
    initial = undefined
  })
  return { loading, failed, allocateDraft, load, takeTicket }
}
