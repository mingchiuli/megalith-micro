export const ssrDataStore = defineStore('ssrDataStore', () => {
  const entries = ref<Record<string, unknown>>({})

  const has = (key: string) => Object.prototype.hasOwnProperty.call(entries.value, key)
  const set = <T>(key: string, value: T) => {
    entries.value[key] = value
  }
  const take = <T>(key: string): T | undefined => {
    const value = entries.value[key] as T | undefined
    delete entries.value[key]
    return value
  }

  const clear = () => {
    entries.value = {}
  }

  return { entries, has, set, take, clear }
})
