import { onBeforeUnmount, onMounted, ref } from 'vue'
import { isAxiosError } from 'axios'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import { useHttp } from '@/http/http'
import type { BlogEdit, CollaborationTicket } from '@/type/entity'

type EditorBootstrap = { editor: BlogEdit; collaboration: CollaborationTicket }

// Keep the lease local to this mounted editor, out of SSR, Pinia and draft persistence.
export const useEditorBootstrap = (
  blogId: string | undefined,
  apply: (editor: BlogEdit) => void
) => {
  const { GET, POST } = useHttp()
  const loading = ref(true)
  const failed = ref(false)
  let disposed = false
  let initial: { ticket: CollaborationTicket } | { error: unknown } | undefined

  const takeTicket = () => {
    const result = initial
    initial = undefined
    if (!result) return
    if ('error' in result) throw result.error
    if (result.ticket.expiresAt > Date.now() + 15_000) return result.ticket
  }

  const load = async () => {
    if (!blogId || disposed) return
    loading.value = true
    failed.value = false
    initial = undefined
    try {
      let opened: EditorBootstrap | CollaborationTicket | undefined
      try {
        const url = buildQueryUrl(API_ENDPOINTS.COLLABORATION.TICKET, { blogId, bootstrap: true })
        opened = await POST<EditorBootstrap | CollaborationTicket>(url, {})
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
  onMounted(load)
  onBeforeUnmount(() => {
    disposed = true
    initial = undefined
  })
  return { loading, failed, load, takeTicket }
}
