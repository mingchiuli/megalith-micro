// Session-local UI state only. Every visit still loads fresh rows with current permissions.
export const adminListsStore = defineStore('adminLists', () => {
  const createPage = () => ({ pageNumber: 1, pageSize: 5 })
  const initial = () => ({
    blogs: { ...createPage(), keywords: '', status: '' as string | number, dates: ['', ''] },
    users: createPage(),
    roles: createPage(),
    deleted: createPage()
  })
  const lists = reactive(initial())
  const clear = () => Object.assign(lists, initial())
  return { lists, clear }
})
