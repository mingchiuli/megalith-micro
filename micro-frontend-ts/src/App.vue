<script setup lang="ts">
import { loginStateStore, themeStore } from '@/stores'
import { useI18n } from 'vue-i18n'
import { useHead } from '@unhead/vue'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import en from 'element-plus/es/locale/lang/en'

const { locale, t } = useI18n({ useScope: 'global' })
const route = useRoute()
const router = useRouter()
const elementLocale = computed(() => (locale.value === 'zh-CN' ? zhCn : en))
const { isDark } = storeToRefs(themeStore())
const loginState = loginStateStore()
const { sessionExpired } = storeToRefs(loginState)
const showGlobalFooter = computed(() => route.meta.layout !== 'system')
const viewKey = computed(() => {
  if (route.name === 'blogs') return route.fullPath
  const blogId = route.params.id
  return route.name === 'blog' && typeof blogId === 'string' ? blogId : undefined
})

const continueToLogin = async () => {
  const redirect = loginState.sessionExpiredRedirect
  sessionExpired.value = false
  await router.push({ name: 'login', query: redirect ? { redirect } : undefined })
}

useHead(() => {
  const titleKey = route.meta.titleKey as string | undefined
  const htmlAttrs = { lang: locale.value, class: isDark.value ? 'dark' : undefined }
  if (titleKey) {
    return { title: t(titleKey), htmlAttrs }
  }
  return { title: route.meta.title as string | undefined, htmlAttrs }
})
</script>

<template>
  <el-config-provider :locale="elementLocale">
    <el-dialog
      :model-value="sessionExpired"
      :title="t('auth.sessionExpiredTitle')"
      :close-on-click-modal="false"
      :close-on-press-escape="false"
      :show-close="false"
      width="420"
    >
      <span>{{ t('auth.sessionExpiredMessage') }}</span>
      <template #footer>
        <el-button type="primary" @click="continueToLogin">
          {{ t('auth.loginAgain') }}
        </el-button>
      </template>
    </el-dialog>
    <div :class="{ 'public-layout': showGlobalFooter }">
      <router-view :key="viewKey" />
      <MyFooterItem v-if="showGlobalFooter" />
    </div>
  </el-config-provider>
</template>

<style scoped>
.public-layout {
  display: flex;
  flex-direction: column;
  min-height: 100svh;
  padding-inline: clamp(16px, 4vw, 32px);
}

.public-layout > .footer {
  width: 100%;
}
</style>

<style>
@import '@/assets/theme.css';

.el-dialog:not(.is-fullscreen) {
  max-width: calc(100% - 32px);
}

@media (max-width: 600px) {
  .el-dialog .el-form-item {
    flex-direction: column;
  }

  .el-dialog .el-form-item .el-form-item__label {
    text-align: left;
    justify-content: flex-start;
    min-width: 100%;
    height: auto;
  }

  .el-dialog .el-form-item__content {
    flex-basis: auto;
  }
}
</style>
