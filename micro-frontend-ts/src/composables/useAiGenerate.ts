import { useHttp } from '@/http/http'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { cleanJsonResponse } from '@/utils/common'
import { logger } from '@/utils/logger'
import { generate } from '@/utils/ollama'
import type { GenerateRequest } from 'ollama/browser'
import type { AiModel, AiModelsResp } from '@/type/entity'
import type { AppLocale } from '@/i18n'
import { useI18n } from 'vue-i18n'

type AiGenerateForm = {
  content: string
  title: string
  description: string
  link: string
}

type WorkflowStep = 0 | 1 | 2 | 3 | 4
type FailedStep = 1 | 2 | 3 | null
type GenerationContext = {
  signal: AbortSignal
  title: string
  description: string
  link: string
  content: string
  model: string
  think?: GenerateRequest['think']
  locale: AppLocale
}

const STEP_LABEL_KEYS: Record<Exclude<FailedStep, null>, string> = {
  1: 'ai.titleSummarySubject',
  2: 'ai.imagePromptSubject',
  3: 'ai.coverImageSubject'
}

const titleSummaryPrompt = (content: string, locale: AppLocale) =>
  locale === 'zh-CN'
    ? `请仔细阅读以下文章：\n${content}，根据文章内容生成标题和摘要：

输出要求：
- 格式：严格的JSON字符串
- title: 不超过10字的标题
- description: 不超过50字的摘要
- 不含任何额外字符和格式标记

示例输出：
{"title": "标题", "description": "文章摘要"}

注意事项：
- 返回内容必须是可直接解析的JSON
- 不要包含markdown、代码块等任何格式标记
- JSON前后不能有空格或其他字符`
    : `Read the following article carefully:\n${content}\nGenerate an English title and summary.

Output requirements:
- Return a strict JSON object only
- title: no more than 10 words
- description: no more than 50 words
- Do not include Markdown, code fences, or any surrounding text

Example:
{"title":"Title","description":"Article summary"}`

const imagePrompt = (content: string, locale: AppLocale) =>
  locale === 'zh-CN'
    ? `请仔细阅读以下文章：\n${content}，根据文章内容生成一张图片的英文提示词。

输出要求：
- 格式：严格的JSON字符串
- imagePrompt: 适合Flux模型生成图片的英文提示词，不超过100字，描述文章的核心场景或意象
- 不含任何额外字符和格式标记

示例输出：
{"imagePrompt": "A beautiful sunny day with blue sky and white clouds, person walking in a park with smile"}

注意事项：
- 返回内容必须是可直接解析的JSON
- 不要包含markdown、代码块等任何格式标记
- JSON前后不能有空格或其他字符`
    : `Read the following article carefully:\n${content}\nGenerate an English prompt for a cover image.

Output requirements:
- Return a strict JSON object only
- imagePrompt: no more than 100 words and focused on the article's central scene or idea
- Do not include Markdown, code fences, or any surrounding text

Example:
{"imagePrompt":"A clear visual scene representing the article's central idea"}`

const parseJsonResponse = (response: string): Record<string, unknown> =>
  JSON.parse(cleanJsonResponse(response)) as Record<string, unknown>

const requiredString = (value: unknown, field: string) => {
  if (typeof value !== 'string' || !value.trim()) {
    throw new Error(`AI response is missing ${field}`)
  }
  return value.trim()
}

export const useAiGenerate = (form: AiGenerateForm, imageModel: string) => {
  const { aiHttpClient } = useHttp()
  const { locale, t } = useI18n()
  const aiModels = ref<AiModel[]>([])
  const aiModel = ref('')
  const aiLoading = ref(false)
  const aiStep = ref<WorkflowStep>(0)
  const failedStep = ref<FailedStep>(null)
  const aiError = ref('')
  const aiThinking = ref('')
  const imageSkipReason = ref('')
  const aiPanelVisible = ref(false)
  const imageGenerating = ref(false)
  const imageProgress = ref(0)
  const generatedImageUrl = ref('')
  const generatedImageBase64 = ref('')
  const generatedImageDialogVisible = ref(false)

  const selectedModel = computed(() => aiModels.value.find((item) => item.model === aiModel.value))
  const imageModelAvailable = computed(() =>
    aiModels.value.some((item) => item.model === imageModel || item.name === imageModel)
  )
  const thinkingSupported = computed(() =>
    Boolean(selectedModel.value?.capabilities?.includes('thinking'))
  )

  const getThinkingOption = (): GenerateRequest['think'] => {
    const model = selectedModel.value
    if (!model?.capabilities?.includes('thinking')) return undefined
    return model.model.toLowerCase().startsWith('gpt-oss') ? 'medium' : true
  }

  let active: AbortController | undefined
  let modelsRequest: AbortController | undefined
  let thinkingBuffer = ''
  let thinkingTimer: ReturnType<typeof setTimeout> | undefined

  const flushThinking = () => {
    if (thinkingTimer !== undefined) globalThis.clearTimeout(thinkingTimer)
    thinkingTimer = undefined
    aiThinking.value = thinkingBuffer
  }
  const appendThinking = (chunk: string) => {
    thinkingBuffer += chunk
    thinkingTimer ??= globalThis.setTimeout(flushThinking, 120)
  }
  const cancelGeneration = () => {
    active?.abort()
    active = undefined
    flushThinking()
    aiLoading.value = false
    imageGenerating.value = false
    imageProgress.value = 0
    aiPanelVisible.value = false
    generatedImageDialogVisible.value = false
    generatedImageBase64.value = ''
    generatedImageUrl.value = ''
  }
  onBeforeUnmount(() => {
    cancelGeneration()
    modelsRequest?.abort()
  })

  const createGenerationContext = (signal: AbortSignal): GenerationContext => ({
    signal,
    title: form.title,
    description: form.description,
    link: form.link,
    content: form.content,
    model: aiModel.value,
    think: getThinkingOption(),
    locale: locale.value as AppLocale
  })

  const loadAiModels = async () => {
    if (modelsRequest || aiModels.value.length) return
    modelsRequest = new AbortController()
    try {
      const response = await aiHttpClient.get<AiModelsResp>(API_ENDPOINTS.AI.GET_MODELS, {
        signal: modelsRequest.signal
      })
      modelsRequest.signal.throwIfAborted()
      aiModels.value = response.data.models
    } catch (error) {
      if (!modelsRequest.signal.aborted) logger.warn('AI 模型列表加载失败:', error)
    } finally {
      modelsRequest = undefined
    }
  }

  const generateText = async (context: GenerationContext, prompt: string) => {
    let fullResponse = ''
    let thinkingStarted = false
    const stream = await generate(
      {
        model: context.model,
        prompt,
        stream: true,
        think: context.think,
        format: 'json'
      },
      context.signal
    )
    for await (const chunk of stream) {
      context.signal.throwIfAborted()
      if (chunk.thinking) {
        if (!thinkingStarted && thinkingBuffer) appendThinking('\n\n')
        thinkingStarted = true
        appendThinking(chunk.thinking)
      }
      if (chunk.response) fullResponse += chunk.response
    }
    context.signal.throwIfAborted()
    return parseJsonResponse(fullResponse)
  }

  const generateImage = async (prompt: string, signal: AbortSignal) => {
    let base64Image = ''
    imageGenerating.value = true
    imageProgress.value = 0

    const stream = await generate(
      {
        model: imageModel,
        prompt,
        stream: true
      },
      signal
    )
    for await (const chunk of stream) {
      signal.throwIfAborted()
      if (chunk.completed !== undefined && chunk.total) {
        imageProgress.value = Math.round((chunk.completed / chunk.total) * 100)
      }
      if (chunk.image) base64Image = chunk.image
    }

    signal.throwIfAborted()
    if (!base64Image) throw new Error('AI response is missing an image')
    return base64Image
  }

  const handleWorkflowError = (error: unknown) => {
    failedStep.value =
      aiStep.value === 1 || aiStep.value === 2 || aiStep.value === 3 ? aiStep.value : null
    const label = failedStep.value
      ? t(STEP_LABEL_KEYS[failedStep.value])
      : t('ai.contentGeneration')
    aiError.value = t('ai.generationFailed', { step: label })
    logger.warn('AI 生成流程失败:', error)
  }

  const run = async (imageOnly: boolean) => {
    if (!form.content || !aiModel.value || aiLoading.value) return
    if (imageOnly && !imageModelAvailable.value) return

    active = new AbortController()
    const context = createGenerationContext(active.signal)
    const { signal, content, locale } = context
    const changed = () => {
      signal.throwIfAborted()
      if (
        form.content === content &&
        form.link === context.link &&
        form.title === context.title &&
        form.description === context.description
      )
        return false
      aiError.value = t('ai.changed')
      return true
    }
    aiPanelVisible.value = true
    generatedImageDialogVisible.value = false
    aiStep.value = imageOnly ? 2 : 1
    failedStep.value = null
    aiError.value = ''
    thinkingBuffer = ''
    flushThinking()
    imageSkipReason.value = ''
    aiLoading.value = true
    try {
      if (!imageOnly) {
        const result = await generateText(context, titleSummaryPrompt(content, locale))
        if (changed()) return
        const title = requiredString(result.title, 'title')
        const description = requiredString(result.description, 'description')
        context.title = form.title = title
        context.description = form.description = description
      }
      if (form.link || !imageModelAvailable.value) {
        imageSkipReason.value = form.link
          ? t('ai.skippedExistingCover')
          : t('ai.skippedUnavailableModel')
        aiStep.value = 4
        return
      }
      aiStep.value = 2
      const result = await generateText(context, imagePrompt(content, locale))
      if (changed()) return
      const prompt = requiredString(result.imagePrompt, 'imagePrompt')
      aiStep.value = 3
      const image = await generateImage(prompt, signal)
      if (changed()) return
      generatedImageUrl.value = `data:image/png;base64,${image}`
      generatedImageBase64.value = image
      generatedImageDialogVisible.value = true
      aiStep.value = 4
    } catch (error) {
      if (!signal.aborted) handleWorkflowError(error)
    } finally {
      if (!signal.aborted) {
        active = undefined
        flushThinking()
        aiLoading.value = false
        imageGenerating.value = false
        imageProgress.value = 0
      }
    }
  }

  return {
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
    aiGenerate: () => run(false),
    regenerateImage: () => run(true)
  }
}
