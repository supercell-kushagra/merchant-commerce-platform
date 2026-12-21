import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react'
import { api, ApiError } from '../api/client'

export type Role = 'CUSTOMER' | 'MERCHANT' | 'ADMIN'

export type CurrentUser = {
  id: string
  email: string
  displayName: string
  role: Role
  /** A shared one-click demo account. */
  demo: boolean
}

type AuthState = {
  user: CurrentUser | null
  loading: boolean
  login: (email: string, password: string) => Promise<void>
  register: (email: string, password: string, displayName: string) => Promise<void>
  demoLogin: (role: Role) => Promise<void>
  logout: () => Promise<void>
}

const AuthContext = createContext<AuthState | null>(null)

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<CurrentUser | null>(null)
  const [loading, setLoading] = useState(true)

  // On start-up, ask the server who is logged in. A 401 simply means "nobody".
  useEffect(() => {
    api<CurrentUser>('/api/auth/me')
      .then(setUser)
      .catch((error: unknown) => {
        if (!(error instanceof ApiError && error.status === 401)) {
          console.error(error)
        }
      })
      .finally(() => setLoading(false))
  }, [])

  const login = useCallback(async (email: string, password: string) => {
    setUser(await api<CurrentUser>('/api/auth/login', { method: 'POST', body: { email, password } }))
  }, [])

  const register = useCallback(async (email: string, password: string, displayName: string) => {
    await api<CurrentUser>('/api/auth/register', { method: 'POST', body: { email, password, displayName } })
    setUser(await api<CurrentUser>('/api/auth/login', { method: 'POST', body: { email, password } }))
  }, [])

  const demoLogin = useCallback(async (role: Role) => {
    setUser(await api<CurrentUser>('/api/auth/demo-login', { method: 'POST', body: { role } }))
  }, [])

  const logout = useCallback(async () => {
    await api<void>('/api/auth/logout', { method: 'POST' })
    setUser(null)
  }, [])

  const value = useMemo(
    () => ({ user, loading, login, register, demoLogin, logout }),
    [user, loading, login, register, demoLogin, logout],
  )
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

// eslint-disable-next-line react-refresh/only-export-components
export function useAuth(): AuthState {
  const context = useContext(AuthContext)
  if (!context) {
    throw new Error('useAuth must be used inside AuthProvider')
  }
  return context
}
