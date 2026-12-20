<script lang="ts" setup>
import {
  type FormInstance,
  type FormRules,
  type UploadFile,
  type UploadProps,
  type UploadRawFile,
  type UploadRequestOptions,
  type UploadUserFile
} from 'element-plus'
import { useHttp } from '@/http/http'
import { useAuth } from '@/utils/auth'
import { Colors } from '@/type/entity'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import { useI18n } from 'vue-i18n'
import { Plus } from '@element-plus/icons-vue'
import { useUniversalData } from '@/composables'

const { t } = useI18n()
const { GET, POST, DELETE, UPLOAD } = useHttp()
const { clearLoginState, submitLogin } = useAuth()
const router = useRouter()
const saveLoading = ref(false)

type Form = {
  username: string
  nickname: string
  password: string
  confirmPassword: string
  avatar: string
  email: string
  phone?: string
  token: string
}

const form: Form = reactive({
  username: '',
  nickname: '',
  password: '',
  confirmPassword: '',
  avatar: '',
  email: '',
  phone: '',
  token: ''
})

const route = useRoute()
const registerToken = route.params.token as string
if (registerToken) {
  form.token = registerToken
}
const username = route.query.username as string
if (username) {
  form.username = username
}

const uploadPercentage = ref(0)
const showPercentage = ref(false)

useUniversalData(
  `register:${registerToken}`,
  () => GET<boolean>(buildQueryUrl(API_ENDPOINTS.AUTH.REGISTER_CHECK, { token: registerToken })),
  (valid) => {
    if (!valid) void router.replace('/blogs')
  }
)

const fileList = ref<UploadUserFile[]>([])

const dialogVisible = ref(false)
const dialogImageUrl = ref('')

const validatePassword = (_rule: unknown, value: string, callback: (error?: Error) => void) => {
  if (value !== form.password) {
    callback(new Error(t('validation.passwordMismatch')))
    return
  }
  callback()
}

const formRules = computed<FormRules<Form>>(() => ({
  username: [
    {
      required: true,
      message: t('validation.enter', { field: t('auth.username') }),
      trigger: 'blur'
    }
  ],
  nickname: [
    {
      required: true,
      message: t('validation.enter', { field: t('auth.nickname') }),
      trigger: 'blur'
    }
  ],
  password: [
    {
      required: true,
      message: t('validation.enter', { field: t('auth.password') }),
      trigger: 'blur'
    }
  ],
  confirmPassword: [
    {
      required: true,
      message: t('validation.enter', { field: t('auth.password') }),
      trigger: 'blur'
    },
    { validator: validatePassword, trigger: 'blur' }
  ],
  avatar: [
    {
      required: false,
      message: t('validation.enter', { field: t('auth.avatarUrl') }),
      trigger: 'blur'
    }
  ],
  email: [
    { required: true, message: t('validation.enter', { field: t('auth.email') }), trigger: 'blur' }
  ],
  phone: [
    { required: false, message: t('validation.enter', { field: t('auth.phone') }), trigger: 'blur' }
  ]
}))

const formRef = ref<FormInstance>()

const upload = async (image: UploadRequestOptions) => {
  await uploadFile(image.file)
}

const uploadFile = async (file: UploadRawFile) => {
  const formdata = new FormData()
  formdata.append('image', file)
  formdata.append('token', registerToken)
  const url = await UPLOAD(
    API_ENDPOINTS.AUTH.REGISTER_IMAGE_UPLOAD,
    formdata,
    uploadPercentage,
    showPercentage
  )
  fileList.value = [
    {
      name: file.name,
      url: url
    }
  ]
  form.avatar = url
  ElNotification({
    title: t('common.operationSuccess'),
    message: t('auth.imageUploadSuccess'),
    type: 'success'
  })
}

const beforeUpload: UploadProps['beforeUpload'] = (rawFile) => {
  if (rawFile.type !== 'image/jpeg' && rawFile.type !== 'image/png') {
    ElMessage.error(t('common.imageFormatError'))
    return false
  } else if (rawFile.size / 1024 / 1024 > 5) {
    ElMessage.error(t('common.imageSizeError'))
    return false
  }
  return true
}

const submitForm = async () => {
  if (!formRef.value || saveLoading.value) return
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  saveLoading.value = true
  try {
    await POST<null>(API_ENDPOINTS.AUTH.REGISTER_SAVE, form)
    ElNotification({
      title: t('common.operationSuccess'),
      message: t('common.editSuccess'),
      type: 'success'
    })
    clearLoginState()
    await submitLogin('PASSWORD', form.username, form.password)
  } finally {
    saveLoading.value = false
  }
}

const handlePictureCardPreview = (file: UploadFile) => {
  dialogImageUrl.value = file.url!
  dialogVisible.value = true
}

const handleRemove = async () => {
  if (!form.avatar) return
  await DELETE<null>(API_ENDPOINTS.AUTH.REGISTER_IMAGE_DELETE, {
    url: form.avatar,
    token: registerToken
  })
  form.avatar = ''
  fileList.value = []
}
</script>

<template>
  <div class="front">
    <el-form
      :model="form"
      :rules="formRules"
      ref="formRef"
      class="father auth-panel"
      label-position="top"
    >
      <el-form-item :label="t('auth.username')" prop="username" class="username">
        <el-input
          v-model="form.username"
          autocomplete="username"
          maxlength="30"
          :disabled="username !== undefined && username !== ''"
        />
      </el-form-item>

      <el-form-item :label="t('auth.nickname')" prop="nickname" class="nickname">
        <el-input v-model="form.nickname" maxlength="30" />
      </el-form-item>

      <el-form-item :label="t('auth.password')" prop="password" class="password">
        <el-input
          v-model="form.password"
          type="password"
          autocomplete="new-password"
          maxlength="30"
        />
      </el-form-item>
      <el-form-item :label="t('auth.confirmPassword')" prop="confirmPassword" class="password">
        <el-input
          v-model="form.confirmPassword"
          type="password"
          autocomplete="new-password"
          maxlength="30"
        />
      </el-form-item>

      <el-form-item class="avatar" :label="t('auth.avatar')">
        <el-upload
          v-model:file-list="fileList"
          action="#"
          list-type="picture-card"
          :before-upload="beforeUpload"
          :limit="1"
          :http-request="upload"
          :on-remove="handleRemove"
          :on-preview="handlePictureCardPreview"
        >
          <el-icon>
            <Plus />
          </el-icon>
        </el-upload>

        <el-dialog v-model="dialogVisible">
          <img style="width: 100%" :src="dialogImageUrl" alt="" />
        </el-dialog>
      </el-form-item>

      <el-form-item v-if="showPercentage" :label="t('common.uploadProgress')" class="progress">
        <el-progress type="line" :percentage="uploadPercentage" :color="Colors" />
      </el-form-item>

      <el-form-item :label="t('auth.email')" prop="email" class="email">
        <el-input v-model="form.email" autocomplete="email" maxlength="30" />
      </el-form-item>

      <el-form-item :label="t('auth.phone')" prop="phone" class="phone">
        <el-input v-model="form.phone" autocomplete="tel" maxlength="30" />
      </el-form-item>

      <div class="submit-button">
        <el-button
          type="primary"
          :loading="saveLoading"
          :disabled="saveLoading"
          @click="submitForm"
          >{{ t('common.submit') }}</el-button
        >
      </div>
    </el-form>
  </div>
</template>

<style scoped>
@import '@/assets/front.css';

.father {
  max-width: 30rem;
  margin-inline: auto;
}

.father .el-input,
.submit-button .el-button {
  height: 40px;
}

.el-form-item {
  margin-bottom: 22px;
}

.submit-button .el-button,
.el-progress {
  width: 100%;
}
</style>
