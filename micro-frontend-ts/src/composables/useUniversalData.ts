import {
  onMounted,
  onBeforeUnmount,
  onServerPrefetch,
  readonly,
  ref,
  shallowRef,
  useSSRContext,
  type Ref
} from 'vue'
import { ssrDataStore } from '@/stores/ssrStore'

type UniversalDataOptions<T> = {
  loading?: Ref<boolean>
  // A refresh can omit directories that were already loaded during bootstrap.
  reload?: () => Promise<T>
}

export type PrefetchFailure = {
  key: string
  reason: unknown
}

type PrefetchContext = {
  prefetchFailures?: PrefetchFailure[]
}

export const useUniversalData = <T>(
  key: string,
  loader: () => Promise<T>,
  apply: (data: T) => void,
  options: UniversalDataOptions<T> = {}
) => {
  const store = ssrDataStore()
  const hydrated = import.meta.env.SSR ? undefined : store.take<T>(key)
  const loading = options.loading ?? ref(hydrated === undefined)
  const error = shallowRef<unknown>()
  let initialized = hydrated !== undefined
  if (hydrated !== undefined) {
    apply(hydrated)
    loading.value = false
  }

  // Initial SPA loads and subsequent refreshes must share the same request order.
  let latest = 0
  onBeforeUnmount(() => {
    latest++
  })
  const execute = async (load: () => Promise<T>) => {
    const request = ++latest
    loading.value = true
    error.value = undefined
    try {
      const data = await load()
      if (request !== latest) return data
      if (import.meta.env.SSR) store.set(key, data)
      apply(data)
      initialized = true
      return data
    } catch (cause) {
      if (request === latest) error.value = cause
      throw cause
    } finally {
      if (request === latest) loading.value = false
    }
  }

  if (import.meta.env.SSR) {
    const ssrContext = useSSRContext<PrefetchContext>()
    onServerPrefetch(() =>
      execute(loader).catch((reason: unknown) => {
        // Never reject a render hook: Vue's development build rethrows inside its error
        // handler, which surfaces as an unhandled rejection and used to kill the SSR
        // process. The route renders with its default state and the failure is reported by
        // the server once the render finishes.
        if (ssrContext) (ssrContext.prefetchFailures ??= []).push({ key, reason })
      })
    )
  } else if (hydrated === undefined) onMounted(() => void execute(loader).catch(() => undefined))

  return {
    refresh: () => execute(initialized && options.reload ? options.reload : loader),
    loading: readonly(loading),
    error: readonly(error)
  }
}
