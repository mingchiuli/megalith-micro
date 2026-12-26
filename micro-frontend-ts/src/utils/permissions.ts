import { buttonStore } from '@/stores'
import type { ButtonProps } from 'element-plus'

export const checkButtonAuth = (name: string) =>
  buttonStore().buttonList.some((item) => item.name === name)

export const getButtonType = (name: string) =>
  buttonStore().buttonList.find((item) => item.name === name)?.icon as
    | ButtonProps['type']
    | undefined

export const getButtonTitle = (name: string) =>
  buttonStore().buttonList.find((item) => item.name === name)?.title
