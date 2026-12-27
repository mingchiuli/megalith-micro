import { describe, expect, it, vi } from 'vitest'
import { createVersionSaver, saveBlogVersion } from '@/utils/blogVersion'
import type { EditForm } from '@/type/entity'
import { Status } from '@/type/entity'

describe('saveBlogVersion', () => {
  it('only reuses an unchanged save from the same editor, epoch and draft revision', async () => {
    const post = vi.fn().mockResolvedValue({ draftRevision: 3, version: { id: 9 } })
    const save = createVersionSaver(post)
    const form: EditForm = {
      id: 7,
      userId: 1,
      title: 't',
      description: 'd',
      content: 'c',
      status: Status.NORMAL,
      link: '',
      sensitiveContentList: [],
      draftRevision: 2
    }
    await save(7, 'a', form, 'one', false)
    form.draftRevision = 3
    expect(await save(7, 'a', form, 'one', true)).toMatchObject({
      revisionId: 9,
      draftRevision: 3,
      epoch: 'a'
    })
    expect(post).toHaveBeenCalledOnce()
    await save(7, 'a', form, 'two', true)
    await save(7, 'a', { ...form, draftRevision: 4 }, 'two', true)
    await save(7, 'b', form, 'two', true)
    await save(7, 'b', form, 'two', false)
    await createVersionSaver(post)(7, 'b', form, 'two', true)
    expect(post).toHaveBeenCalledTimes(6)
  })

  it('persists one version request and returns the updated draft revision', async () => {
    const version = {
      id: 9,
      blogId: 7,
      versionNo: 2,
      origin: 'DRAFT' as const,
      title: 'title',
      firstPublishedAt: undefined,
      createdBy: 1,
      createdAt: '2026-11-01 10:00:00',
      description: 'description',
      content: 'content',
      link: '',
      renderMode: 'NORMAL' as const,
      sensitiveContent: []
    }
    const post = vi.fn().mockResolvedValue({ draftRevision: 3, version })
    const form: EditForm = {
      id: 7,
      userId: 1,
      title: 'title',
      description: 'description',
      content: 'content',
      status: Status.NORMAL,
      draftRevision: 2,
      link: '',
      sensitiveContentList: []
    }

    const saved = await saveBlogVersion(post, 7, form)

    expect(post).toHaveBeenCalledOnce()
    expect(post).toHaveBeenCalledWith('/sys/blog/7/versions', form)
    expect(saved.draftRevision).toBe(3)
    expect(saved.version.id).toBe(9)
  })
})
