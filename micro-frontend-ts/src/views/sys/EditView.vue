<script lang="ts" setup>
import type { FormInstance, FormRules } from 'element-plus'
import { useRequiredRules } from '@/composables/admin/useRequiredRules'
import { useHttp } from '@/http/http'
import {
  type BlogEdit,
  type BlogPermissions,
  ButtonAuth,
  Status,
  type EditForm,
  type SensitiveItem,
  SensitiveType
} from '@/type/entity'
import EditorLoadingItem from '@/components/sys/EditorLoadingItem.vue'
import EditorLoadError from '@/components/sys/EditorLoadError.vue'
import { checkButtonAuth, getButtonTitle, getButtonType } from '@/utils/permissions'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { AI_MODELS } from '@/config/aiConfig'
import { useAiGenerate } from '@/composables/useAiGenerate'
import { useI18n } from 'vue-i18n'
import { useEditorBootstrap } from '@/composables/useEditorBootstrap'
import {
  clearEditorMetadataDraft,
  createEditorMetadataDraftKey,
  createEditorYjsPersistenceKey,
  loadEditorMetadataDraft,
  loadEditorRecoveryDrafts,
  readPersistedYjsDraft,
  type EditorMetadataDraft,
  saveEditorMetadataDraft,
  toEditorMetadataDraft
} from '@/config/editorDraft'
import { useEditorDraftIdentity } from '@/composables/useEditorDraftIdentity'
import { loginStateStore } from '@/stores'
import { logger } from '@/utils/logger'
import { getSensitiveTagType, getSensitiveText } from '@/utils/sensitive'
import { draftPayload, useDraftAutosave } from '@/composables/useDraftAutosave'
import { createVersionSaver } from '@/utils/blogVersion'

const { t } = useI18n()
const { POST } = useHttp()
const router = useRouter()
const imageModel = AI_MODELS.IMAGE_MODEL
const submitLoading = ref(false)
const route = useRoute()
const blogId = computed(() => route.query.id as string | undefined)
const loginState = loginStateStore()
const { sessionExpired } = storeToRefs(loginState)
const collaborationReady = ref(false)
const draftUserId = loginState.user?.id ?? 0
const form: EditForm = reactive({
  id: 0,
  userId: 0,
  title: '',
  description: '',
  content: '',
  status: 0,
  draftRevision: undefined,
  link: '',
  sensitiveContentList: []
})

const metadataDraftKey = computed(() =>
  createEditorMetadataDraftKey(
    draftUserId,
    String(form.id || blogId.value || 'new'),
    form.collaborationEpoch
  )
)
const yjsPersistenceKey = computed(() =>
  createEditorYjsPersistenceKey(
    draftUserId,
    String(form.id || blogId.value || 'new'),
    form.collaborationEpoch
  )
)
const recoveryDrafts = ref<EditorMetadataDraft[]>([])

const {
  aiModels,
  aiModel,
  aiLoading,
  aiStep,
  failedStep,
  aiError,
  aiThinking,
  imageSkipReason,
  thinkingSupported,
  aiPanelVisible,
  imageGenerating,
  imageProgress,
  generatedImageUrl,
  generatedImageBase64,
  generatedImageDialogVisible,
  loadAiModels,
  cancelGeneration,
  aiGenerate,
  regenerateImage
} = useAiGenerate(form, imageModel)

const permissions = ref<BlogPermissions>({
  collaborate: false,
  commit: false,
  manageMetadata: false,
  manageAssets: false
})

const sensitiveTags = computed(() =>
  form.sensitiveContentList.map(({ type, startIndex, endIndex }) => ({
    type,
    startIndex,
    content: getSensitiveText(type, form).substring(startIndex, endIndex),
    color: getSensitiveTagType(type)
  }))
)

const formRef = ref<FormInstance>()
const { enter, select } = useRequiredRules()
const formRules = computed<FormRules<EditForm>>(() => ({
  title: enter('common.title'),
  description: enter('common.description'),
  content: enter('common.content'),
  status: select('common.status')
}))

const handleAiGenerate = async () => {
  formRef.value?.clearValidate(['title', 'description'])
  await aiGenerate()
}

const canCommit = computed(
  () => permissions.value.commit && collaborationReady.value && !sessionExpired.value
)
const autosaveEnabled = computed(
  () => canCommit.value && checkButtonAuth(ButtonAuth.SYS_EDIT_SAVE_DRAFT)
)
const autosave = useDraftAutosave(form, autosaveEnabled, submitLoading, (id, payload) =>
  POST<{ draftRevision: number }>(API_ENDPOINTS.BLOG_ADMIN.SAVE_DRAFT(id), payload)
)
const { status: draftStatus } = autosave
const metadataStatus = ref<'pending' | 'saved' | 'failed'>()
const reconnecting = ref(false)
const persistenceFailed = ref(false)

const onCollaborationReady = () => {
  collaborationReady.value = true
  reconnecting.value = false
}

const saveOrReuseVersion = createVersionSaver(POST)
const saveDraft = async (publishing = false) => {
  const epoch = form.collaborationEpoch
  await autosave.beforeManualSave()
  if (!canCommit.value || !form.id || !epoch || epoch !== form.collaborationEpoch || editorDisposed)
    return
  const sent = autosave.snapshot.value
  const saved = await saveOrReuseVersion(form.id, epoch, draftPayload(form), sent, publishing)
  if (editorDisposed || epoch !== form.collaborationEpoch) return
  form.draftRevision = saved.draftRevision
  autosave.acknowledge(sent)
  return saved
}

const clearLocalDraftAfterSave = async (published: boolean) => {
  if (autosave.dirty.value || editorDisposed) return
  const key = yjsPersistenceKey.value
  metadataWrite++
  if (metadataDraftSaveTask !== undefined) {
    globalThis.clearTimeout(metadataDraftSaveTask)
    metadataDraftSaveTask = undefined
  }
  await Promise.all([
    clearEditorMetadataDraft(metadataDraftKey.value),
    // Deleting an active Yjs database also detaches subsequent offline edits.
    published
      ? import('@/config/editorConfig').then(({ clearYjsDraft }) => clearYjsDraft(key))
      : undefined
  ]).catch((error) => {
    logger.warn('Failed to clear the saved editor draft:', error)
  })
  if (!autosave.dirty.value) metadataStatus.value = undefined
}

const saveVersion = async (ref: FormInstance) => {
  if (!canCommit.value || submitLoading.value) return
  await ref.validate(async (valid) => {
    if (!valid || submitLoading.value || !canCommit.value) return
    try {
      submitLoading.value = true
      if (!(await saveDraft())) return
      await clearLocalDraftAfterSave(false)
      ElNotification({
        title: t('common.operationSuccess'),
        message: t('admin.saveDraftVersion'),
        type: 'success',
        duration: 1000
      })
    } catch {
      // The HTTP layer presents the failure; keep the editor usable.
    } finally {
      submitLoading.value = false
    }
  })
}

const publish = async (ref: FormInstance) => {
  if (!canCommit.value || submitLoading.value) return
  await ref.validate(async (valid) => {
    if (!valid || submitLoading.value || !canCommit.value) return
    try {
      submitLoading.value = true
      const version = await saveDraft(true)
      if (!version || !canCommit.value) return
      if (autosave.dirty.value) {
        ElMessage.warning(t('admin.changedDuringSave'))
        return
      }
      const epoch = form.collaborationEpoch
      await POST<null>(API_ENDPOINTS.BLOG_ADMIN.PUBLISH(form.id!), {
        revisionId: version.revisionId,
        draftRevision: version.draftRevision,
        collaborationEpoch: version.epoch,
        accessMode: form.status === Status.BLOCK ? 1 : 0
      })
      if (editorDisposed || epoch !== form.collaborationEpoch) return
      if (autosave.dirty.value) {
        await handleEpochChanged()
        return
      }
      await clearLocalDraftAfterSave(true)
      ElNotification({
        title: t('common.operationSuccess'),
        message: t('admin.publish'),
        type: 'success',
        duration: 1000
      })
      router.push({ name: 'system-blogs' })
    } catch {
      // The HTTP layer presents the failure; keep the editor usable.
    } finally {
      submitLoading.value = false
    }
  })
}

const handleTagClose = (type: SensitiveType, startIndex: number) => {
  form.sensitiveContentList = form.sensitiveContentList.filter(
    (item) => item.type !== type || item.startIndex !== startIndex
  )
}

const dealSensitive = (payload: SensitiveItem) => {
  const duplicate = form.sensitiveContentList.some(
    (item) =>
      item.type === payload.type &&
      (item.startIndex === payload.startIndex || item.endIndex === payload.endIndex)
  )
  if (!duplicate) form.sensitiveContentList.push(payload)
}

const createEditor = () => {
  // Fetch alongside draft allocation/bootstrap, but mount only after metadata recovery.
  const module = import('@/components/sys/EditorItem.vue').then((m) => m.default)
  // The loader may not be mounted yet when the download fails. It owns the retry UI.
  void module.catch(() => undefined)
  return defineAsyncComponent({
    loader: () => module,
    loadingComponent: EditorLoadingItem,
    delay: 0,
    errorComponent: () =>
      h(EditorLoadError, {
        onRetry: () => {
          CustomEditorItem.value = createEditor()
        }
      }),
    timeout: 15000
  })
}
const CustomEditorItem = shallowRef<ReturnType<typeof createEditor>>()

const editorReady = ref(false)
let metadataDraftReady = false
let metadataDraftSaveTask: ReturnType<typeof setTimeout> | undefined
let editorDisposed = false
let metadataWrite = 0

const restoreMetadataDraft = async () => {
  try {
    const draft = await loadEditorMetadataDraft(metadataDraftKey.value)
    if (draft) {
      form.title = draft.title
      form.description = draft.description
      form.status = draft.status
      form.link = draft.link
      form.sensitiveContentList = draft.sensitiveContentList.map((item) => ({ ...item }))
    }
  } catch (error) {
    metadataStatus.value = 'failed'
    logger.warn('Failed to restore the editor metadata draft:', error)
  } finally {
    metadataDraftReady = true
    editorReady.value = true
    void loadRecoveryDrafts().catch((error) =>
      logger.warn('Failed to load recovery copies:', error)
    )
  }
}

const flushMetadata = () => {
  if (metadataDraftSaveTask === undefined) return
  globalThis.clearTimeout(metadataDraftSaveTask)
  metadataDraftSaveTask = undefined
  const write = metadataWrite
  void saveEditorMetadataDraft(toEditorMetadataDraft(metadataDraftKey.value, form))
    .then(() => {
      if (!editorDisposed && write === metadataWrite) metadataStatus.value = 'saved'
    })
    .catch((error) => {
      if (!editorDisposed && write === metadataWrite) metadataStatus.value = 'failed'
      logger.warn('Failed to persist the editor metadata draft:', error)
    })
}

watch(
  () => [form.title, form.description, form.status, form.link, form.sensitiveContentList],
  () => {
    if (!metadataDraftReady || sessionExpired.value) return
    metadataWrite++
    metadataStatus.value = 'pending'
    if (metadataDraftSaveTask !== undefined) globalThis.clearTimeout(metadataDraftSaveTask)
    metadataDraftSaveTask = globalThis.setTimeout(flushMetadata, 300)
  },
  { deep: true }
)

const applyEditContent = (data: BlogEdit) => {
  form.title = data.title
  form.description = data.description
  form.content = data.content
  form.link = data.link
  form.status = data.status
  form.collaborationEpoch = data.collaborationEpoch
  form.draftRevision = data.draftRevision
  form.id = data.id
  form.userId = data.userId
  form.sensitiveContentList = data.sensitiveContentList
  permissions.value = data.permissions
  autosave.reset()
  if (form.collaborationEpoch) void restoreMetadataDraft()
}

const {
  loading: loadContent,
  failed: editorFailed,
  allocateDraft,
  load: retryEditor,
  takeTicket
} = useEditorBootstrap(blogId, applyEditContent)

const { failed: draftCreationFailed, createDraft } = useEditorDraftIdentity(
  blogId.value,
  allocateDraft,
  async (id) => {
    if (blogId.value) return
    const failure = await router.replace({
      path: route.path,
      query: { ...route.query, id: String(id) }
    })
    if (failure) throw failure
  }
)

const loadRecoveryDrafts = async () => {
  const id = String(form.id)
  const drafts = await loadEditorRecoveryDrafts(draftUserId, id, metadataDraftKey.value)
  for (const draft of drafts) {
    if (draft.content === undefined) {
      draft.content = await readPersistedYjsDraft(draft.key.replace(':metadata:', ':yjs:')).catch(
        () => ''
      )
    }
  }
  // Legacy new-article drafts cannot be attributed to any individual article.
  const legacyKey = `megalith:editor:metadata:v1:${draftUserId}:new`
  const legacy = await loadEditorMetadataDraft(legacyKey).catch(() => undefined)
  const legacyContent =
    legacy?.content ??
    (await readPersistedYjsDraft(legacyKey.replace(':metadata:', ':yjs:')).catch(() => ''))
  if (legacy || legacyContent)
    drafts.push({ ...(legacy ?? toEditorMetadataDraft(legacyKey, form)), content: legacyContent })
  const legacyBlogKey = `megalith:editor:metadata:v1:${draftUserId}:${id}`
  if (!drafts.some((draft) => draft.key === legacyBlogKey)) {
    const content = await readPersistedYjsDraft(legacyBlogKey.replace(':metadata:', ':yjs:')).catch(
      () => ''
    )
    if (content) drafts.push({ ...toEditorMetadataDraft(legacyBlogKey, form), content })
  }
  recoveryDrafts.value = [
    ...new Map([...recoveryDrafts.value, ...drafts].map((draft) => [draft.key, draft])).values()
  ]
}

const onAuthorizationPaused = () => {
  cancelGeneration()
  collaborationReady.value = false
}

const handleEpochChanged = async () => {
  onAuthorizationPaused()
  metadataDraftReady = false
  editorReady.value = false
  loadContent.value = true
  autosave.reset()
  metadataWrite++
  metadataStatus.value = undefined
  persistenceFailed.value = false
  reconnecting.value = false
  if (metadataDraftSaveTask !== undefined) globalThis.clearTimeout(metadataDraftSaveTask)
  metadataDraftSaveTask = undefined
  const recovery = {
    ...toEditorMetadataDraft(`${metadataDraftKey.value}:recovery:${Date.now()}`, form),
    content: form.content
  }
  recoveryDrafts.value.unshift(recovery)
  await saveEditorMetadataDraft(recovery).catch((error) => {
    metadataStatus.value = 'failed'
    logger.warn('Failed to retain recovery copy:', error)
  })
  await retryEditor()
}

const saveShortcut = (event: KeyboardEvent) => {
  if (
    !(event.ctrlKey || event.metaKey) ||
    event.altKey ||
    event.shiftKey ||
    event.isComposing ||
    event.key.toLowerCase() !== 's'
  )
    return
  if (!formRef.value || !canCommit.value || !checkButtonAuth(ButtonAuth.SYS_EDIT_COMMIT)) return
  event.preventDefault()
  if (!event.repeat) void saveVersion(formRef.value)
}

watch(sessionExpired, (expired) => {
  if (!expired) return
  onAuthorizationPaused()
  flushMetadata()
})

onMounted(() => {
  CustomEditorItem.value = createEditor()
  window.addEventListener('keydown', saveShortcut)
  window.addEventListener('pagehide', flushMetadata)
})

onBeforeUnmount(() => {
  editorDisposed = true
  flushMetadata()
  window.removeEventListener('keydown', saveShortcut)
  window.removeEventListener('pagehide', flushMetadata)
})
</script>

<template>
  <div class="father">
    <el-alert
      v-if="draftCreationFailed"
      type="error"
      :closable="false"
      :title="t('admin.draftCreationFailed')"
    >
      <el-button @click="createDraft">{{ t('collaboration.retry') }}</el-button>
    </el-alert>
    <el-alert
      v-if="editorFailed"
      type="error"
      :closable="false"
      :title="t('admin.editorLoadFailed')"
    >
      <el-button @click="retryEditor">{{ t('blog.retry') }}</el-button>
    </el-alert>
    <el-collapse v-if="recoveryDrafts.length">
      <el-collapse-item :title="t('admin.recoveryCopies')">
        <div v-for="draft in recoveryDrafts" :key="draft.key">
          <p>{{ draft.title }} — {{ new Date(draft.updatedAt).toLocaleString() }}</p>
          <el-input :model-value="draft.title" :aria-label="t('common.title')" readonly />
          <el-input
            :model-value="draft.description"
            :aria-label="t('common.description')"
            readonly
          />
          <el-input
            type="textarea"
            :rows="6"
            :model-value="draft.content"
            :aria-label="t('common.content')"
            readonly
          />
        </div>
      </el-collapse-item>
    </el-collapse>
    <el-form :model="form" :rules="formRules" ref="formRef">
      <BlogMetadataFields
        v-model:title="form.title"
        v-model:description="form.description"
        v-model:status="form.status"
        :manage-metadata="permissions.manageMetadata && !sessionExpired"
        :sensitive-tags="sensitiveTags"
        @sensitive="dealSensitive"
        @remove-sensitive="handleTagClose"
      >
        <template #description-actions>
          <BlogAiActions
            @open-models="loadAiModels"
            v-model:model="aiModel"
            :models="aiModels"
            :loading="aiLoading"
            :content-ready="Boolean(form.content)"
            :manage-metadata="permissions.manageMetadata && !sessionExpired"
            @generate="handleAiGenerate"
            @cancel="cancelGeneration"
          />
        </template>

        <template #after-description>
          <BlogAiPanel
            :visible="aiPanelVisible"
            :step="aiStep"
            :failed-step="failedStep"
            :error="aiError"
            :thinking="aiThinking"
            :image-skip-reason="imageSkipReason"
            :thinking-supported="thinkingSupported"
            :image-generating="imageGenerating"
            :image-progress="imageProgress"
          />
        </template>
      </BlogMetadataFields>

      <BlogCoverField
        v-model:link="form.link"
        v-model:generated-dialog-visible="generatedImageDialogVisible"
        :manage-assets="permissions.manageAssets && !sessionExpired"
        :generated-image-url="generatedImageUrl"
        :generated-image-base64="generatedImageBase64"
        :image-generating="imageGenerating"
        :blog-id="form.id || undefined"
        @regenerate="regenerateImage"
      />

      <el-form-item class="content" prop="content">
        <CustomEditorItem
          v-if="
            CustomEditorItem && !loadContent && editorReady && form.id && form.collaborationEpoch
          "
          :key="`${form.id}:${form.collaborationEpoch}`"
          :blog-id="form.id"
          :take-initial-ticket="takeTicket"
          :collaboration-epoch="form.collaborationEpoch"
          @epoch-changed="handleEpochChanged"
          @authorization-paused="onAuthorizationPaused"
          v-model:content="form.content"
          @ready="onCollaborationReady"
          @reconnecting="reconnecting = true"
          @persistence-failed="persistenceFailed = true"
          @sensitive="dealSensitive"
          :form-status="form.status"
          :manage-assets="permissions.manageAssets && !sessionExpired"
        />
        <EditorLoadingItem v-else-if="!editorFailed && !draftCreationFailed" />
      </el-form-item>

      <div v-if="editorReady && !loadContent && !sessionExpired" class="draft-status" role="status">
        <span v-if="reconnecting">{{ t('collaboration.reconnecting') }}</span>
        <span v-if="metadataStatus === 'failed' || persistenceFailed" class="save-failed">{{
          t('collaboration.persistenceErrorTitle')
        }}</span>
        <span v-else-if="metadataStatus === 'saved' && autosave.dirty.value">{{
          t('admin.metadataSaved')
        }}</span>
        <template v-if="canCommit">
          <span :class="{ 'save-failed': draftStatus === 'saveFailed' }">{{
            t(`admin.${draftStatus}`)
          }}</span>
          <el-button
            v-if="draftStatus === 'saveFailed' && autosave.canSave.value"
            link
            type="primary"
            @click="autosave.retry"
            >{{ t('blog.retry') }}</el-button
          >
        </template>
      </div>
      <div class="submit-button">
        <el-button
          :disabled="submitLoading || !canCommit"
          :loading="submitLoading"
          :type="getButtonType(ButtonAuth.SYS_EDIT_COMMIT)"
          v-if="checkButtonAuth(ButtonAuth.SYS_EDIT_COMMIT)"
          @click="saveVersion(formRef!)"
          >{{ getButtonTitle(ButtonAuth.SYS_EDIT_COMMIT) }}</el-button
        >
        <el-button
          :disabled="submitLoading || !canCommit"
          :loading="submitLoading"
          type="primary"
          v-if="checkButtonAuth(ButtonAuth.SYS_EDIT_PUBLISH)"
          @click="publish(formRef!)"
          >{{ t('admin.publish') }}</el-button
        >
      </div>
    </el-form>
  </div>
</template>

<style scoped>
.father {
  max-width: 60rem;
  margin: 0 auto;
}

.draft-status {
  display: flex;
  min-height: 1.5em;
  justify-content: flex-end;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.save-failed {
  color: var(--el-color-danger);
}

.submit-button {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  row-gap: 10px;
}

.content {
  --editor-height: clamp(280px, 64dvh, 840px);
  margin: 24px auto;
}

.content :deep(.el-form-item__content) {
  min-width: 0;
}

@media (min-width: 1600px) {
  .father {
    max-width: 72rem;
  }
}
</style>
