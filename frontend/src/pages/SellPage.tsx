import { useState, type FormEvent } from 'react'
import { Navigate, useNavigate } from 'react-router'
import { api, ApiError } from '../api/client'
import { useAuth } from '../auth/AuthContext'

/** Merchant application: creates a merchant login and a PENDING store, then logs in. */
export function SellPage() {
  const { user, login } = useAuth()
  const navigate = useNavigate()
  const [form, setForm] = useState({ storeName: '', displayName: '', email: '', password: '' })
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  if (user) {
    return <Navigate to={user.role === 'MERCHANT' ? '/merchant' : '/'} replace />
  }

  function update(field: keyof typeof form, value: string) {
    setForm({ ...form, [field]: value })
  }

  async function onSubmit(event: FormEvent) {
    event.preventDefault()
    setError(null)
    setSubmitting(true)
    try {
      await api('/api/merchant-applications', { method: 'POST', body: form })
      await login(form.email, form.password)
      navigate('/merchant')
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Something went wrong. Please try again.')
    } finally {
      setSubmitting(false)
    }
  }

  const input = 'mt-1 w-full rounded border border-slate-300 px-3 py-2'
  return (
    <div className="mx-auto mt-16 max-w-sm rounded-lg border border-slate-200 bg-white p-6 shadow-sm">
      <h1 className="text-xl font-semibold">Sell on Merchant Commerce</h1>
      <p className="mt-1 mb-4 text-sm text-slate-500">
        Your store starts as pending. You can add products straight away; customers see them once an
        administrator activates your store.
      </p>
      <form onSubmit={onSubmit} className="space-y-3">
        <label className="block text-sm">
          Store name
          <input className={input} value={form.storeName} onChange={(e) => update('storeName', e.target.value)} required maxLength={100} />
        </label>
        <label className="block text-sm">
          Your name
          <input className={input} value={form.displayName} onChange={(e) => update('displayName', e.target.value)} required maxLength={100} />
        </label>
        <label className="block text-sm">
          Email
          <input type="email" className={input} value={form.email} onChange={(e) => update('email', e.target.value)} required autoComplete="email" />
        </label>
        <label className="block text-sm">
          Password
          <input type="password" className={input} value={form.password} onChange={(e) => update('password', e.target.value)} required minLength={8} maxLength={72} autoComplete="new-password" />
        </label>
        {error && <p className="text-sm text-red-600" role="alert">{error}</p>}
        <button type="submit" disabled={submitting} className="w-full rounded bg-slate-900 px-4 py-2 text-white disabled:opacity-50">
          {submitting ? 'Please wait…' : 'Apply'}
        </button>
      </form>
    </div>
  )
}
