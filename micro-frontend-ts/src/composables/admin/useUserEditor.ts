import type { FormRules } from 'element-plus'
import { computed, reactive } from 'vue'
import { Status } from '@/type/entity'
import { useRequiredRules } from './useRequiredRules'

export type UserForm = {
  id?: number
  username: string
  nickname: string
  password: string
  avatar: string
  email: string
  phone: string
  status: Status
  roles: string[]
}

const emptyForm = (): UserForm => ({
  id: undefined,
  username: '',
  nickname: '',
  password: '',
  avatar: '',
  email: '',
  phone: '',
  status: Status.NORMAL,
  roles: []
})
export const useUserEditor = () => {
  const { enter, select } = useRequiredRules()
  const form = reactive(emptyForm())
  const formRules = computed<FormRules<UserForm>>(() => ({
    username: enter('auth.username'),
    nickname: enter('auth.nickname'),
    password: form.id === undefined ? { ...enter('auth.password'), whitespace: true } : [],
    avatar: enter('auth.avatarUrl'),
    email: enter('auth.email'),
    phone: enter('auth.phone'),
    roles: select('auth.role'),
    status: select('common.status')
  }))
  const clearForm = () => Object.assign(form, emptyForm())

  return { form, formRules, clearForm }
}
