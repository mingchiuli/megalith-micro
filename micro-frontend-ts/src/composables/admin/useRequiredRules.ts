import { useI18n } from 'vue-i18n'

// Build each rule inside the form's computed getter so messages follow locale changes.
export const useRequiredRules = () => {
  const { t } = useI18n()
  const rule = (message: 'validation.enter' | 'validation.select', field: string) => ({
    required: true,
    message: t(message, { field: t(field) }),
    trigger: 'blur'
  })
  return {
    enter: (field: string) => rule('validation.enter', field),
    select: (field: string) => rule('validation.select', field)
  }
}
