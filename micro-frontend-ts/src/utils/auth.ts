import { useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { API_ENDPOINTS } from '@/config/apiConfig'
import { useHttp } from '@/http/http'
import { clearAuthStores } from '@/router'
import { loginStateStore, menuStore } from '@/stores'
import type { LoginType, Menu, UserInfo } from '@/type/entity'

export const useAuth = () => {
  const api = useHttp()
  const router = useRouter()
  const pinia = getActivePinia()
  if (!pinia) throw new Error('Pinia is not available in the current app')

  const clearLoginState = () => clearAuthStores(router, pinia)

  const logout = async (): Promise<void> => {
    try {
      await api.POST<null>(API_ENDPOINTS.AUTH.TOKEN_LOGOUT, {})
    } finally {
      clearLoginState()
    }
  }

  const submitLogin = async (loginType: LoginType, username: string, password: string) => {
    if (!username || !password) return
    const session = await api.POST<{ user: UserInfo; menu: Menu } | undefined>(
      API_ENDPOINTS.AUTH.LOGIN,
      {
        loginType,
        principal: username,
        credential: password
      }
    )
    const loginState = loginStateStore(pinia)
    const redirect = router.currentRoute.value.query.redirect
    const target =
      typeof redirect === 'string' ? redirect : (loginState.sessionExpiredRedirect ?? '/backend')
    clearLoginState()
    loginState.login = true
    // The guard installs the new routes. Older Auth versions return cookies only.
    loginState.user = session?.user
    menuStore(pinia).menuTree = session?.menu
    await router.push(target)
  }

  return { clearLoginState, logout, submitLogin }
}
