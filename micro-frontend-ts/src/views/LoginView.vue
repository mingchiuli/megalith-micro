<script lang="ts" setup>
import type { LoginStruct, LoginType } from '@/type/entity'
import { useHttp } from '@/http/http'
import { useAuth } from '@/utils/auth'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { useI18n } from 'vue-i18n'

const { locale, t } = useI18n()
const { POST } = useHttp()
const { submitLogin } = useAuth()
const mailButtonDisable = ref(false)
const smsButtonDisable = ref(false)
const buttonText = ref(t('auth.sendCode'))
const buttonMiles = ref(120)
const radioSelect = ref<LoginType>('PASSWORD')
const radioSMS = ref(false)
const radioEmail = ref(false)
const loginLoading = ref(false)
const loginInfo = reactive<LoginStruct>({
  username: '',
  password: ''
})

// Start the layout download while the user types, without mounting it or fetching private data.
const preloadLayout = () => {
  void import('@/views/sys/SystemView.vue').catch(() => undefined)
}

const triggerSubmitLogin = async (username: string, password: string) => {
  if (loginLoading.value) return
  try {
    loginLoading.value = true
    await submitLogin(radioSelect.value, username, password)
  } finally {
    loginLoading.value = false
  }
}

const handleLoginTypeChange = () => {
  switch (radioSelect.value) {
    case 'SMS':
      radioSMS.value = true
      radioEmail.value = false
      buttonText.value = t('auth.sendSms')
      break
    case 'EMAIL':
      radioEmail.value = true
      radioSMS.value = false
      buttonText.value = t('auth.sendEmail')
      break
    default:
      radioSMS.value = false
      radioEmail.value = false
      break
  }
  loginInfo.password = ''
}

watch(locale, () => {
  if (buttonMiles.value < 120) {
    buttonText.value = t('auth.waitSeconds', { seconds: buttonMiles.value })
  } else if (radioSelect.value === 'EMAIL') {
    buttonText.value = t('auth.sendEmail')
  } else if (radioSelect.value === 'SMS') {
    buttonText.value = t('auth.sendSms')
  } else {
    buttonText.value = t('auth.sendCode')
  }
})

let interval: ReturnType<typeof setInterval> | undefined
const sendCode = (via: string) => {
  if (!loginInfo.username) return
  smsButtonDisable.value = true
  mailButtonDisable.value = true
  POST(API_ENDPOINTS.AUTH.SEND_CODE(via), { loginName: loginInfo.username })
    .then(() => {
      ElMessage.success(t('auth.sent'))
      interval = setInterval(() => {
        buttonText.value = t('auth.waitSeconds', { seconds: buttonMiles.value })
        buttonMiles.value--
        if (buttonMiles.value <= -1) {
          clearInterval(interval)
          buttonText.value = t('auth.sendCode')
          mailButtonDisable.value = false
          smsButtonDisable.value = false
          buttonMiles.value = 120
        }
      }, 1000)
    })
    .catch(() => {
      mailButtonDisable.value = false
      smsButtonDisable.value = false
    })
}

onBeforeUnmount(() => {
  if (interval) {
    clearInterval(interval)
  }
})

const credentialPlaceholder = computed(() => {
  if (radioSelect.value === 'PASSWORD') return t('auth.password')
  return radioSelect.value === 'EMAIL' ? t('auth.emailCode') : t('auth.smsCode')
})
</script>

<template>
  <div class="front">
    <div class="login-panel auth-panel" @focusin.once="preloadLayout">
      <el-radio-group v-model="radioSelect" class="dialog-select">
        <el-radio-button
          @change="handleLoginTypeChange"
          :label="t('auth.password')"
          value="PASSWORD"
        />
        <el-radio-button @change="handleLoginTypeChange" :label="t('auth.email')" value="EMAIL" />
        <el-radio-button @change="handleLoginTypeChange" :label="t('auth.sms')" value="SMS" />
      </el-radio-group>
      <el-input
        v-model="loginInfo.username"
        autocomplete="username"
        :placeholder="t('auth.loginName')"
        clearable
      />
      <el-input
        v-model="loginInfo.password"
        type="text"
        :autocomplete="radioSelect === 'PASSWORD' ? 'current-password' : 'one-time-code'"
        :placeholder="credentialPlaceholder"
        @keyup.enter="triggerSubmitLogin(loginInfo.username, loginInfo.password)"
        clearable
        :show-password="radioSelect === 'PASSWORD' ? true : false"
      />
      <div class="dialog-footer">
        <el-button
          type="primary"
          :loading="loginLoading"
          :disabled="loginLoading"
          @click="triggerSubmitLogin(loginInfo.username, loginInfo.password)"
          >{{ t('auth.login') }}</el-button
        >
        <el-button
          type="primary"
          v-show="radioEmail"
          @click="sendCode('email')"
          :disabled="mailButtonDisable"
          >{{ buttonText }}</el-button
        >
        <el-button
          type="primary"
          v-show="radioSMS"
          @click="sendCode('sms')"
          :disabled="smsButtonDisable"
          >{{ buttonText }}</el-button
        >
      </div>
    </div>
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.front {
  display: grid;
  place-items: center;
}

.login-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
  width: min(100%, 25rem);
}

.login-panel .el-input,
.dialog-footer .el-button {
  height: 42px;
}

.dialog-select {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  padding: 4px;
  background: var(--el-fill-color-light);
  border-radius: 12px;
  margin-bottom: 8px;
}

.dialog-select :deep(.el-radio-button .el-radio-button__inner) {
  width: 100%;
  padding: 11px 4px;
  border: none;
  border-radius: var(--el-border-radius-base);
  background: transparent;
}

.dialog-select :deep(input:not(:focus-visible) + .el-radio-button__inner) {
  outline: none;
}

.dialog-select :deep(.el-radio-button.is-active) {
  border-radius: var(--el-border-radius-base);
  box-shadow: 0 1px 4px rgb(0 0 0 / 10%);
}

.dialog-select :deep(.el-radio-button.is-active input:checked + .el-radio-button__inner) {
  background: var(--el-bg-color);
  box-shadow: none;
  color: var(--el-color-primary);
  font-weight: 600;
}

.dialog-select :deep(input:focus-visible + .el-radio-button__inner) {
  outline: 2px solid var(--el-color-primary);
}

.dialog-footer {
  display: flex;
  flex-wrap: wrap;
  row-gap: 12px;
  margin-top: 8px;
}

.dialog-footer .el-button {
  flex: 1;
}
</style>
