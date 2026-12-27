import type { BlogVersionSaveResponse, EditForm } from '@/type/entity'
import { API_ENDPOINTS } from '@/config/apiConfig'

type Post = <T>(url: string, body: unknown) => Promise<T>

export const saveBlogVersion = (post: Post, blogId: number, form: EditForm) =>
  post<BlogVersionSaveResponse>(API_ENDPOINTS.BLOG_ADMIN.SAVE_VERSION(blogId), form)

// Scoped to a mounted editor. A manual save always creates a new version.
export const createVersionSaver = (post: Post) => {
  let last:
    | { blogId: number; epoch: string; snapshot: string; draftRevision: number; revisionId: number }
    | undefined
  return async (
    blogId: number,
    epoch: string,
    form: EditForm,
    snapshot: string,
    publishing: boolean
  ) => {
    if (
      publishing &&
      last &&
      last.blogId === blogId &&
      last.epoch === epoch &&
      last.draftRevision === form.draftRevision &&
      last.snapshot === snapshot
    ) {
      return last
    }
    const { draftRevision, version } = await saveBlogVersion(post, blogId, form)
    last = { blogId, epoch, snapshot, draftRevision, revisionId: version.id }
    return last
  }
}
