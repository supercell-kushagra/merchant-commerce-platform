import { useEffect, useState, type FormEvent } from 'react'
import { Link, Navigate } from 'react-router'
import { api, ApiError } from '../api/client'
import { useAuth, type Role } from '../auth/AuthContext'

type Mode = 'login' | 'register'

const HOME: Record<Role, string> = { CUSTOMER: '/', MERCHANT: '/merchant', ADMIN: '/admin' }

const DEMO_CHOICES: { role: Role; title: string; text: string }[] = [
  { role: 'CUSTOMER', title: 'Shop as a customer', text: 'Fill a cart from several stores and pay with a test card.' },
  { role: 'MERCHANT', title: 'Run a store', text: 'Accept, ship and deliver orders, and manage stock and prices.' },
]

/** One-click sign-in to the shared demo accounts, shown only when the server offers them. */
function DemoSignIn() {
  const { demoLogin } = useAuth()
  const [roles, setRoles] = useState<Role[]>([])
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api<{ roles: Role[] }>('/api/auth/demo-accounts').then((data) => setRoles(data.roles)).catch(() => setRoles([]))
  }, [])

  const choices = DEMO_CHOICES.filter((choice) => roles.includes(choice.role))
  if (choices.length === 0) {
    return null
  }
  return (
    <div className="mb-5 rounded-lg border border-slate-200 bg-slate-50 p-4">
      <p className="text-sm font-medium">Try the demo, no sign-up needed</p>
      <div className="mt-3 grid gap-2">
        {choices.map((choice) => (
          <button
            key={choice.role}
            type="button"
            onClick={() => demoLogin(choice.role).catch(() => setError('The demo is unavailable right now.'))}
            className="rounded-md border border-slate-300 bg-white px-3 py-2 text-left hover:border-slate-900"
          >
            <span className="block text-sm font-medium">{choice.title}</span>
            <span className="block text-xs text-slate-500">{choice.text}</span>
          </button>
        ))}
      </div>
      <p className="mt-3 text-xs text-slate-500">Shared demo accounts: other visitors may use them at the same time.</p>
      {error && <p className="mt-2 text-sm text-red-600" role="alert">{error}</p>}
    </div>
  )
}

export function AuthPage({ mode }: { mode: Mode }) {
  const { user, login, register } = useAuth()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  if (user) {
    return <Navigate to={HOME[user.role]} replace />
  }

  async function onSubmit(event: FormEvent) {
    event.preventDefault()
    setError(null)
    setSubmitting(true)
    try {
      if (mode === 'login') {
        await login(email, password)
      } else {
        await register(email, password, displayName)
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Something went wrong. Please try again.')
    } finally {
      setSubmitting(false)
    }
  }

  const isLogin = mode === 'login'
  return (
    <div className="mx-auto mt-16 max-w-sm rounded-lg border border-slate-200 bg-white p-6 shadow-sm">
      {isLogin && <DemoSignIn />}
      <h1 className="mb-4 text-xl font-semibold">{isLogin ? 'Log in' : 'Create an account'}</h1>
      <form onSubmit={onSubmit} className="space-y-3">
        {!isLogin && (
          <label className="block text-sm">
            Name
            <input
              className="mt-1 w-full rounded border border-slate-300 px-3 py-2"
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              required
              maxLength={100}
            />
          </label>
        )}
        <label className="block text-sm">
          Email
          <input
            type="email"
            className="mt-1 w-full rounded border border-slate-300 px-3 py-2"
            value={email}
            onChange={(e) => setEmail(e.target.value)}
            required
            autoComplete="email"
          />
        </label>
        <label className="block text-sm">
          Password
          <input
            type="password"
            className="mt-1 w-full rounded border border-slate-300 px-3 py-2"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            required
            minLength={isLogin ? undefined : 8}
            maxLength={72}
            autoComplete={isLogin ? 'current-password' : 'new-password'}
          />
        </label>
        {error && <p className="text-sm text-red-600" role="alert">{error}</p>}
        <button
          type="submit"
          disabled={submitting}
          className="w-full rounded bg-slate-900 px-4 py-2 text-white disabled:opacity-50"
        >
          {submitting ? 'Please wait…' : isLogin ? 'Log in' : 'Create account'}
        </button>
      </form>
      <p className="mt-4 text-sm text-slate-600">
        {isLogin ? (
          <>No account? <Link className="underline" to="/register">Create one</Link></>
        ) : (
          <>Already registered? <Link className="underline" to="/login">Log in</Link></>
        )}
      </p>
    </div>
  )
}
