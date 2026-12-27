<script lang="ts" setup>
import { useHttp } from '@/http/http'
import { findOccurrences } from '@/utils/sensitive'
import {
  SensitiveType,
  Status,
  type CollaborationTicket,
  type SensitiveItem,
  type SensitiveContentItem,
  Colors
} from '@/type/entity'
import {
  createCollaborationSession,
  createYjsBindingTransaction,
  COLLABORATION_CONNECTION_NOTICE_DELAY_MS,
  COLLABORATION_INITIAL_SYNC_TIMEOUT_MS,
  COLLABORATION_TICKET_RECONNECT_MAX_AGE_MS,
  collaborationPhaseAfterDisconnect,
  isCollaborationEditable,
  shouldRefreshCollaborationTicket,
  type CollaborationEvent,
  type CollaborationPhase,
  type CollaborationSession
} from '@/config/editorConfig'
import { createEditorYjsPersistenceKey } from '@/config/editorDraft'
import { API_ENDPOINTS, buildQueryUrl } from '@/config/apiConfig'
import type { Footers, ToolbarNames, ExposeParam } from 'md-editor-v3'
import { MdEditor } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import '@/utils/highlight'
import MarkdownPreview from '@/components/MarkdownPreview.vue'
import { previewFeatures } from '@/utils/markdown'
import { ExportPDF, Emoji } from '@vavt/v3-extension'
import { themeStore } from '@/stores'
import { loginStateStore } from '@/stores'
import { sanitizeHtml } from '@/utils/sanitize'
import { logger } from '@/utils/logger'
import { useI18n } from 'vue-i18n'
import { RefreshRight } from '@element-plus/icons-vue'

const { t } = useI18n()
const { POST, UPLOAD } = useHttp()

const loginState = loginStateStore()
const { sessionExpired } = storeToRefs(loginState)
const user = loginState.user || { nickname: 'Anonymous', avatar: '', id: 0 }

// 主题管理
const theme = themeStore()
const { isDark } = storeToRefs(theme)
const editorTheme = computed(() => (isDark.value ? 'dark' : 'light'))

const toolbars: ToolbarNames[] = [
  'revoke',
  'next',
  'bold',
  1,
  'underline',
  'italic',
  '-',
  'title',
  'strikeThrough',
  'sub',
  'sup',
  'quote',
  'unorderedList',
  'orderedList',
  'task',
  '-',
  'codeRow',
  'code',
  'link',
  'image',
  'table',
  'mermaid',
  'katex',
  '-',
  0,
  'pageFullscreen',
  'fullscreen',
  'preview',
  'htmlPreview',
  'catalog',
  'github'
]
const footers: Footers[] = ['markdownTotal', 0, '=', 1, 'scrollSwitch']

const emit = defineEmits<{
  sensitive: [payload: SensitiveItem]
  ready: []
  epochChanged: []
  authorizationPaused: []
  reconnecting: []
  persistenceFailed: []
}>()

const { formStatus, manageAssets, blogId, collaborationEpoch, takeInitialTicket } = defineProps<{
  takeInitialTicket?: () => CollaborationTicket | undefined
  blogId: number
  collaborationEpoch: string
  formStatus: number
  manageAssets: boolean
}>()

const content = defineModel<string>('content', { default: '' })
const features = computed(() => previewFeatures(content.value))
// MdEditor mounts its plugin loaders even with the preview closed. For math
// and diagrams mount only the preview, never re-key the live CodeMirror/Y.Doc.
const richPreview = defineComponent({
  inheritAttrs: false,
  setup: () => () => h(MarkdownPreview, { id: 'md-editor-live', content: content.value })
})
const previewComponent = computed(() => {
  const { noKatex, noMermaid, noEcharts } = features.value
  return noKatex && noMermaid && noEcharts ? undefined : richPreview
})

const uploadPercentage = ref(0)
const showPercentage = ref(false)
const showSensitiveListDialog = ref(false)

const selectSensitiveData = ref<SensitiveContentItem[]>([])

const handleClose = () => {
  selectSensitiveData.value = []
  showSensitiveListDialog.value = false
}

const selectWord = ({ startIndex, endIndex }: SensitiveContentItem) => {
  emit('sensitive', { startIndex, endIndex, type: SensitiveType.CONTENT })
  handleClose()
}

const editorRef = useTemplateRef<ExposeParam>('editorRef')
const authorizationPaused = ref(false)
const collaborationReady = ref(false)
const collaborationPhase = ref<CollaborationPhase>('initializing')
const collaborationRecovering = ref(false)
const collaborationEditable = computed(() =>
  isCollaborationEditable(
    collaborationReady.value,
    sessionExpired.value || authorizationPaused.value
  )
)
let disposed = false
let collaborationGeneration = 0
let collaborationSession: CollaborationSession | undefined
let collaborationTicketIssuedAt = 0
let ticketRefreshPromise: Promise<CollaborationTicket> | undefined
let activeTicket: CollaborationTicket | undefined
let leaseExpiryTask: number | undefined
let initializationPromise: Promise<void> | undefined
let recoveryPromise: Promise<void> | undefined
let recoveryRequested = false
let recoveryForceTicketRequested = false
let recoveryRestartRequested = false
const TICKET_RENEWAL_LEAD_MS = 15_000
let ticketRefreshTask: number | undefined
let ticketRenewalFailures = 0
let initialSyncTimeoutTask: number | undefined
let initializationRetryTask: number | undefined
let disconnectNoticeTask: number | undefined
let initializationRetryCount = 0
let lastConnectionNotificationAt = 0
let connectionNoticeShown = false

const pauseAuthorization = () => {
  if (disposed || authorizationPaused.value) return
  if (leaseExpiryTask !== undefined) window.clearTimeout(leaseExpiryTask)
  collaborationReady.value = false
  authorizationPaused.value = true
  collaborationPhase.value = 'expired'
  stopTicketRefresh()
  collaborationSession?.disconnect()
  emit('authorizationPaused')
}

const issueCollaborationTicket = async () => {
  const initial = takeInitialTicket?.()
  if (initial) return initial
  return POST<CollaborationTicket>(
    buildQueryUrl(API_ENDPOINTS.COLLABORATION.TICKET, {
      blogId,
      renew: activeTicket ? true : undefined
    }),
    {}
  )
}

const acquireCollaborationTicket = (
  maxAge = COLLABORATION_TICKET_RECONNECT_MAX_AGE_MS
): Promise<CollaborationTicket | undefined> => {
  if (disposed || authorizationPaused.value) return Promise.resolve(undefined)
  if (
    !shouldRefreshCollaborationTicket(collaborationTicketIssuedAt, maxAge) &&
    activeTicket &&
    activeTicket.expiresAt > Date.now()
  )
    return Promise.resolve(activeTicket)
  if (!ticketRefreshPromise) {
    ticketRefreshPromise = issueCollaborationTicket()
      .then((ticket) => {
        if (disposed || authorizationPaused.value || sessionExpired.value) return ticket
        if (ticket.collaborationEpoch !== collaborationEpoch) {
          pauseAuthorization()
          emit('epochChanged')
          throw new Error('Collaboration epoch changed')
        }
        if (ticket.expiresAt <= Date.now()) throw new Error('Collaboration authorization expired')
        activeTicket = ticket
        collaborationTicketIssuedAt = Date.now()
        ticketRenewalFailures = 0
        stopTicketRefresh()
        if (collaborationSession) startTicketRefresh()
        if (leaseExpiryTask !== undefined) window.clearTimeout(leaseExpiryTask)
        leaseExpiryTask = window.setTimeout(pauseAuthorization, ticket.expiresAt - Date.now())
        return ticket
      })
      .catch((error) => {
        const status = error?.response?.status
        if (status === 401 || status === 403) pauseAuthorization()
        throw error
      })
      .finally(() => {
        ticketRefreshPromise = undefined
      })
  }
  return ticketRefreshPromise
}

const startTicketRefresh = () => {
  if (
    disposed ||
    sessionExpired.value ||
    ticketRefreshTask !== undefined ||
    !activeTicket ||
    authorizationPaused.value
  )
    return
  const renew = () => {
    ticketRefreshTask = undefined
    if (disposed || sessionExpired.value || authorizationPaused.value) return
    void acquireCollaborationTicket(0)
      .then((ticket) => {
        if (ticket && !disposed && !authorizationPaused.value)
          collaborationSession?.restart(ticket.ticket)
      })
      .catch((error) => {
        logger.warn('Failed to renew collaboration authorization:', error)
        if (!disposed && !authorizationPaused.value) {
          const delay = Math.min(1000 * 2 ** Math.min(ticketRenewalFailures++, 3), 5000)
          ticketRefreshTask = window.setTimeout(renew, delay)
        }
      })
  }
  ticketRefreshTask = window.setTimeout(
    renew,
    Math.max(1000, activeTicket.expiresAt - Date.now() - TICKET_RENEWAL_LEAD_MS)
  )
}

const stopTicketRefresh = () => {
  if (ticketRefreshTask === undefined) return
  window.clearTimeout(ticketRefreshTask)
  ticketRefreshTask = undefined
}

const clearInitialSyncTimeout = () => {
  if (initialSyncTimeoutTask === undefined) return
  window.clearTimeout(initialSyncTimeoutTask)
  initialSyncTimeoutTask = undefined
}

const clearInitializationRetry = () => {
  if (initializationRetryTask === undefined) return
  window.clearTimeout(initializationRetryTask)
  initializationRetryTask = undefined
}

const notifyCollaborationEvent = (event: CollaborationEvent) => {
  if (sessionExpired.value || event.type === 'synced') return

  const notifications = {
    initialized: {
      title: t('collaboration.initializedTitle'),
      message: t('collaboration.initializedMessage'),
      type: 'success' as const,
      duration: 2000
    },
    connected: {
      title: t('collaboration.connectedTitle'),
      message: t('collaboration.connectedMessage'),
      type: 'success' as const,
      duration: 2000
    },
    disconnected: {
      title: t('collaboration.disconnectedTitle'),
      message: t('collaboration.disconnectedMessage'),
      type: 'warning' as const,
      duration: 2000
    },
    'connection-error': {
      title: t('collaboration.errorTitle'),
      message: t('collaboration.errorMessage'),
      type: 'error' as const,
      duration: 3000
    },
    'persistence-error': {
      title: t('collaboration.persistenceErrorTitle'),
      message: t('collaboration.persistenceErrorMessage'),
      type: 'warning' as const,
      duration: 5000
    }
  }

  if (event.type === 'connection-closed') {
    ElNotification({
      title: t('collaboration.disconnectedTitle'),
      message: t('collaboration.closedMessage', {
        code: event.code,
        reason: event.reason || t('common.unknown')
      }),
      type: 'warning',
      duration: 3000
    })
    return
  }
  ElNotification(notifications[event.type])
}

const notifyConnectionIssue = (event: CollaborationEvent) => {
  const now = Date.now()
  if (now - lastConnectionNotificationAt < 5000) return
  lastConnectionNotificationAt = now
  notifyCollaborationEvent(event)
}

const clearConnectionNotice = () => {
  if (disconnectNoticeTask === undefined) return
  window.clearTimeout(disconnectNoticeTask)
  disconnectNoticeTask = undefined
}

// Transient drops and deliberate restarts recover on their own, so a connection
// notice is only raised after the collaboration stayed unsynchronized.
const scheduleConnectionNotice = (event: CollaborationEvent) => {
  if (disconnectNoticeTask !== undefined || connectionNoticeShown || sessionExpired.value) return
  disconnectNoticeTask = window.setTimeout(() => {
    disconnectNoticeTask = undefined
    if (
      disposed ||
      sessionExpired.value ||
      authorizationPaused.value ||
      collaborationPhase.value === 'ready'
    )
      return
    if (collaborationReady.value) emit('reconnecting')
    connectionNoticeShown = true
    notifyConnectionIssue(event)
  }, COLLABORATION_CONNECTION_NOTICE_DELAY_MS)
}

const armInitialSyncTimeout = () => {
  clearInitialSyncTimeout()
  if (disposed || sessionExpired.value || authorizationPaused.value || collaborationReady.value)
    return

  initialSyncTimeoutTask = window.setTimeout(() => {
    initialSyncTimeoutTask = undefined
    if (disposed || sessionExpired.value || authorizationPaused.value || collaborationReady.value)
      return

    collaborationPhase.value = 'failed'
    notifyConnectionIssue({ type: 'connection-error' })
    void recoverCollaboration(true, true).finally(armInitialSyncTimeout)
  }, COLLABORATION_INITIAL_SYNC_TIMEOUT_MS)
}

const scheduleInitializationRetry = () => {
  if (
    disposed ||
    sessionExpired.value ||
    authorizationPaused.value ||
    initializationRetryTask !== undefined
  )
    return
  const delay = Math.min(1000 * 2 ** initializationRetryCount, 10_000)
  initializationRetryCount += 1
  initializationRetryTask = window.setTimeout(() => {
    initializationRetryTask = undefined
    void initializeCollaboration()
  }, delay)
}

const handleCollaborationEvent = (event: CollaborationEvent, generation: number) => {
  if (
    disposed ||
    authorizationPaused.value ||
    generation !== collaborationGeneration ||
    sessionExpired.value
  )
    return

  switch (event.type) {
    case 'initialized':
      notifyCollaborationEvent(event)
      return
    case 'connected':
      collaborationPhase.value = collaborationReady.value ? 'reconnecting' : 'syncing'
      return
    case 'synced': {
      clearConnectionNotice()
      if (!collaborationReady.value) {
        const view = editorRef.value?.getEditorView()
        const session = collaborationSession
        if (!view || !session) return
        view.dispatch(
          createYjsBindingTransaction(view.state.doc.length, event.content, session.config)
        )
        collaborationReady.value = true
        notifyCollaborationEvent({ type: 'connected' })
      } else if (connectionNoticeShown) {
        connectionNoticeShown = false
        notifyCollaborationEvent({ type: 'connected' })
      }
      clearInitialSyncTimeout()
      clearInitializationRetry()
      initializationRetryCount = 0
      collaborationRecovering.value = false
      collaborationPhase.value = 'ready'
      emit('ready')
      startTicketRefresh()
      return
    }
    case 'disconnected':
      collaborationPhase.value = collaborationPhaseAfterDisconnect(collaborationReady.value)
      scheduleConnectionNotice(event)
      void recoverCollaboration(false, false)
      return
    case 'connection-error':
      collaborationPhase.value = collaborationPhaseAfterDisconnect(collaborationReady.value)
      scheduleConnectionNotice(event)
      void recoverCollaboration(false, false)
      return
    case 'connection-closed': {
      const terminal = event.code >= 4400 && event.code < 4500
      collaborationPhase.value =
        terminal && !collaborationReady.value
          ? 'failed'
          : collaborationReady.value
            ? 'reconnecting'
            : 'connecting'
      scheduleConnectionNotice(event)
      void recoverCollaboration(terminal, terminal)
      return
    }
    case 'persistence-error':
      emit('persistenceFailed')
      notifyCollaborationEvent(event)
      return
  }
}

const initializeCollaboration = async () => {
  if (disposed || sessionExpired.value || authorizationPaused.value || collaborationSession) return
  if (initializationPromise) return initializationPromise

  const generation = ++collaborationGeneration
  collaborationPhase.value = 'initializing'
  const task = (async () => {
    const collaborationToken = await acquireCollaborationTicket(0)
    if (!collaborationToken) throw new Error('Collaboration ticket is unavailable')

    const session = await createCollaborationSession(
      collaborationToken.roomId,
      collaborationToken.ticket,
      user,
      (event) => handleCollaborationEvent(event, generation),
      createEditorYjsPersistenceKey(user.id, String(blogId), collaborationEpoch)
    )
    if (
      disposed ||
      sessionExpired.value ||
      authorizationPaused.value ||
      generation !== collaborationGeneration
    ) {
      session.destroy()
      return
    }

    collaborationSession = session
    collaborationPhase.value = 'connecting'
    session.connect()
    startTicketRefresh()
    armInitialSyncTimeout()
  })()

  initializationPromise = task
  try {
    await task
  } catch (error) {
    if (!disposed && generation === collaborationGeneration) {
      collaborationPhase.value = 'failed'
      logger.error('Failed to initialize collaborative editor:', error)
      notifyConnectionIssue({ type: 'connection-error' })
      scheduleInitializationRetry()
    }
  } finally {
    if (initializationPromise === task) initializationPromise = undefined
  }
}

const recoverCollaboration = async (forceTicket: boolean, restart: boolean) => {
  if (disposed || sessionExpired.value || authorizationPaused.value) return
  if (!collaborationSession) {
    await initializeCollaboration()
    return
  }
  recoveryRequested = true
  recoveryForceTicketRequested ||= forceTicket
  recoveryRestartRequested ||= restart
  if (recoveryPromise) return recoveryPromise

  collaborationRecovering.value = true
  const task = (async () => {
    while (recoveryRequested) {
      const shouldForceTicket = recoveryForceTicketRequested
      const shouldRestart = recoveryRestartRequested
      recoveryRequested = false
      recoveryForceTicketRequested = false
      recoveryRestartRequested = false

      const token = await acquireCollaborationTicket(
        shouldForceTicket ? 0 : COLLABORATION_TICKET_RECONNECT_MAX_AGE_MS
      )
      if (disposed || sessionExpired.value || authorizationPaused.value || !collaborationSession)
        return
      if (shouldRestart) collaborationSession.restart(token?.ticket)
      else if (token) collaborationSession.updateToken(token.ticket)
    }
  })()
  recoveryPromise = task
  try {
    await task
  } catch (error) {
    logger.error('Failed to recover collaboration:', error)
    if (!collaborationReady.value) collaborationPhase.value = 'failed'
  } finally {
    if (recoveryPromise === task) recoveryPromise = undefined
    collaborationRecovering.value = false
  }
}

const retryCollaboration = () => {
  authorizationPaused.value = false
  clearInitializationRetry()
  if (collaborationSession) {
    void recoverCollaboration(true, true).finally(armInitialSyncTimeout)
  } else {
    void initializeCollaboration()
  }
}

const handleVisibilityChange = () => {
  if (
    document.visibilityState !== 'visible' ||
    disposed ||
    sessionExpired.value ||
    authorizationPaused.value
  )
    return
  if (activeTicket && activeTicket.expiresAt <= Date.now()) {
    pauseAuthorization()
    return
  }
  if (ticketRefreshPromise || recoveryPromise || initializationPromise) return
  const nearExpiry = !activeTicket || activeTicket.expiresAt - Date.now() <= TICKET_RENEWAL_LEAD_MS
  if (collaborationPhase.value === 'ready' && !nearExpiry) return
  void recoverCollaboration(nearExpiry, true).finally(armInitialSyncTimeout)
}

const onUploadImg = async (files: File[], callback: (urls: string[]) => void) => {
  if (!manageAssets) return
  const formdata = new FormData()
  formdata.append('image', files[0]!, files[0]!.name)
  const url = await UPLOAD(
    API_ENDPOINTS.BLOG_ADMIN.OSS_UPLOAD,
    formdata,
    uploadPercentage,
    showPercentage
  )
  callback([url])
}

const selectSensitiveText = () => {
  if (!manageAssets || formStatus !== Status.SENSITIVE_FILTER) return
  const items = findOccurrences(content.value, document.getSelection()?.toString() ?? '')
  if (items.length === 1) selectWord(items[0]!)
  else if (items.length > 1) {
    selectSensitiveData.value = items
    showSensitiveListDialog.value = true
  }
}

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange)
  void initializeCollaboration()
})

watch(sessionExpired, (expired) => {
  if (!expired) return
  collaborationPhase.value = 'expired'
  clearInitialSyncTimeout()
  clearInitializationRetry()
  clearConnectionNotice()
  stopTicketRefresh()
  collaborationSession?.disconnect()
})

onBeforeUnmount(() => {
  disposed = true
  if (leaseExpiryTask !== undefined) window.clearTimeout(leaseExpiryTask)
  collaborationGeneration += 1
  document.removeEventListener('visibilitychange', handleVisibilityChange)
  clearInitialSyncTimeout()
  clearInitializationRetry()
  clearConnectionNotice()
  stopTicketRefresh()
  collaborationSession?.destroy()
  collaborationSession = undefined
})
</script>

<template>
  <el-dialog
    v-model="showSensitiveListDialog"
    :title="t('admin.selectWord')"
    width="500"
    :before-close="handleClose"
  >
    <el-table :data="selectSensitiveData" @row-click="selectWord" border stripe>
      <el-table-column
        property="startIndex"
        :label="t('admin.startPosition')"
        align="center"
        width="100"
      />
      <el-table-column
        property="endIndex"
        :label="t('admin.endPosition')"
        align="center"
        width="100"
      />
      <el-table-column property="content" :label="t('common.content')" align="center">
        <template #default="scope">
          <el-text>
            {{ scope.row.startContent }}
            <el-text tag="mark">{{ scope.row.content }}</el-text>
            {{ scope.row.endContent }}
          </el-text>
        </template>
      </el-table-column>
    </el-table>
  </el-dialog>

  <div
    v-if="
      (authorizationPaused || (collaborationPhase === 'failed' && !collaborationReady)) &&
      !sessionExpired
    "
    class="collaboration-status"
    role="alert"
  >
    <el-text type="danger">{{
      t(
        authorizationPaused
          ? 'collaboration.authorizationPaused'
          : 'collaboration.syncFailedMessage'
      )
    }}</el-text>
    <el-tooltip :content="t('collaboration.retry')">
      <el-button
        circle
        :icon="RefreshRight"
        :loading="collaborationRecovering"
        :aria-label="t('collaboration.retry')"
        @click="retryCollaboration"
      />
    </el-tooltip>
  </div>

  <MdEditor
    v-model="content"
    no-mermaid
    no-katex
    no-echarts
    :preview-component="previewComponent"
    :no-upload-img="!manageAssets"
    @mouseup="selectSensitiveText"
    :preview="false"
    :toolbars="toolbars"
    :toolbarsExclude="['github']"
    @on-upload-img="onUploadImg"
    :footers="footers"
    :theme="editorTheme"
    :disabled="!collaborationEditable"
    :sanitize="sanitizeHtml"
    ref="editorRef"
    id="md-editor"
  >
    <template #defToolbars>
      <ExportPDF v-model="content" :sanitize="sanitizeHtml" v-bind="features" />
      <Emoji />
    </template>
    <template #defFooters>
      <el-progress
        v-if="showPercentage"
        type="line"
        :percentage="uploadPercentage"
        :color="Colors"
        status="success"
      />
    </template>
  </MdEditor>
</template>

<style scoped>
#md-editor {
  --md-bk-color-outstand: var(--el-fill-color);
  --md-bk-hover-color: var(--el-fill-color-light);
  --md-hover-color: var(--el-color-primary);
  --md-bk-color: var(--el-bg-color);
  --md-border-color: var(--el-border-color);
  --md-color: var(--el-text-color-regular);
  min-width: 0;
}

#md-editor:not(.md-editor-fullscreen, :fullscreen) {
  height: clamp(280px, 64dvh, 840px);
  border-radius: var(--el-border-radius-base);
}

#md-editor :deep(.md-editor-toolbar-wrapper),
#md-editor :deep(.md-editor-footer) {
  background: var(--el-fill-color-lighter);
  overflow-x: auto;
  overscroll-behavior-inline: contain;
  white-space: nowrap;
}

#md-editor :deep(.md-editor-toolbar-item) {
  min-width: 28px;
  min-height: 32px;
  justify-content: center;
  border-radius: var(--el-border-radius-small);
}

#md-editor :deep(.md-editor-footer) {
  height: 32px;
}

@media (pointer: coarse) {
  #md-editor :deep(.md-editor-toolbar-item) {
    min-width: 40px;
    min-height: 40px;
  }
}

@media (max-width: 680px) {
  #md-editor :deep(.cm-content) {
    font-size: 16px;
  }
}

.el-progress {
  width: 100px;
  display: inline-flex;
}

.collaboration-status {
  display: flex;
  min-height: 40px;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 0;
}
</style>
