<script lang="ts" setup>
import { themeStore } from '@/stores'
import { useI18n } from 'vue-i18n'

const { locale, t } = useI18n()
const language = computed(() => (locale.value === 'zh-CN' ? 'zh-CN' : 'en'))

const activeName = ref('first')
const { isDark } = storeToRefs(themeStore())

const getGiscusTheme = () => (isDark.value ? 'dark' : 'light')

const createGiscusScript = (): HTMLScriptElement => {
  const giscus = document.createElement('script')
  giscus.type = 'text/javascript'
  giscus.async = true
  giscus.setAttribute(
    'data-repo',
    import.meta.env.VITE_GISCUS_REPO || 'mingchiuli/megalith-talk-repo'
  )
  giscus.setAttribute('data-repo-id', import.meta.env.VITE_GISCUS_REPO_ID || 'R_kgDOGoA_3A')
  giscus.setAttribute('data-category', import.meta.env.VITE_GISCUS_CATEGORY || 'Announcements')
  giscus.setAttribute(
    'data-category-id',
    import.meta.env.VITE_GISCUS_CATEGORY_ID || 'DIC_kwDOGoA_3M4CiCk5'
  )
  giscus.setAttribute('data-mapping', 'pathname')
  giscus.setAttribute('data-strict', '0')
  giscus.setAttribute('data-reactions-enabled', '1')
  giscus.setAttribute('data-emit-metadata', '0')
  giscus.setAttribute('data-input-position', 'bottom')
  giscus.setAttribute('data-theme', getGiscusTheme())
  giscus.setAttribute('data-lang', language.value)
  giscus.crossOrigin = 'anonymous'
  giscus.src = 'https://giscus.app/client.js'
  return giscus
}

const createDisqusScript = (): HTMLScriptElement => {
  const disqus = document.createElement('script')
  disqus.src = `https://${import.meta.env.VITE_DISQUS_SHORTNAME || 'chiu-1'}.disqus.com/embed.js`
  disqus.setAttribute('data-timestamp', new Date().toString())
  return disqus
}

const container = useTemplateRef<HTMLElement>('container')
const disqus = useTemplateRef<HTMLElement>('disqus')
const giscus = useTemplateRef<HTMLElement>('giscus')
const near = ref(false)
const loaded = new Set<string>()
const failures = reactive(new Set<string>())
let observer: IntersectionObserver | undefined

const configureGiscus = () => {
  const frame = giscus.value?.querySelector('iframe')
  frame?.contentWindow?.postMessage(
    { giscus: { setConfig: { theme: getGiscusTheme(), lang: language.value } } },
    'https://giscus.app'
  )
}

const loadComments = () => {
  const tab = activeName.value
  const host = tab === 'first' ? disqus.value : giscus.value
  if (!near.value || !host || loaded.has(tab)) return
  failures.delete(tab)
  loaded.add(tab)
  const script = tab === 'first' ? createDisqusScript() : createGiscusScript()
  script.onerror = () => {
    script.remove()
    loaded.delete(tab)
    failures.add(tab)
  }
  host.appendChild(script)
}

watch([near, activeName], loadComments, { flush: 'post' })
watch([language, isDark], configureGiscus)
onMounted(() => {
  if (typeof IntersectionObserver === 'undefined') {
    near.value = true
    return
  }
  observer = new IntersectionObserver(
    (entries) => {
      if (!entries.some((entry) => entry.isIntersecting)) return
      near.value = true
      observer?.disconnect()
    },
    { rootMargin: '240px' }
  )
  observer.observe(container.value!)
})
onBeforeUnmount(() => observer?.disconnect())
</script>

<template>
  <div id="comment-div" ref="container">
    <el-tabs :stretch="true" v-model="activeName">
      <el-tab-pane label="Disqus" name="first">
        <div id="disqus_thread" ref="disqus" style="width: inherit"></div>
      </el-tab-pane>
      <el-tab-pane label="Giscus" name="second">
        <div
          id="giscus_thread"
          class="giscus"
          ref="giscus"
          @load.capture="configureGiscus"
          style="width: inherit"
        ></div>
      </el-tab-pane>
    </el-tabs>
    <p v-if="failures.has(activeName)" role="status">
      {{ t('blog.commentsUnavailable') }}
      <el-button link type="primary" @click="loadComments">{{ t('blog.retry') }}</el-button>
    </p>
  </div>
</template>

<style scoped>
#comment-div {
  margin: auto;
  width: 100%;
}
</style>
