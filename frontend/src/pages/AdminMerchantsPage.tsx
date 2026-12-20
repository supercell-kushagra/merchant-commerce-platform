import { useCallback, useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'

type Merchant = { id: string; name: string; status: 'PENDING' | 'ACTIVE' | 'SUSPENDED'; createdAt: string }

/** Administrators activate and suspend stores. Every real change is written to the audit log. */
export function AdminMerchantsPage() {
  const [merchants, setMerchants] = useState<Merchant[]>([])
  const [error, setError] = useState<string | null>(null)

  const load = useCallback(() => {
    api<Merchant[]>('/api/admin/merchants')
      .then(setMerchants)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load merchants'))
  }, [])

  useEffect(load, [load])

  async function act(merchant: Merchant, action: 'activate' | 'suspend') {
    if (action === 'suspend' && !window.confirm(`Suspend ${merchant.name}? Its products will be hidden from customers.`)) {
      return
    }
    try {
      await api(`/api/admin/merchants/${merchant.id}/${action}`, { method: 'POST' })
      setError(null)
      load()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Action failed')
    }
  }

  const badge: Record<Merchant['status'], string> = {
    PENDING: 'bg-amber-100 text-amber-900',
    ACTIVE: 'bg-emerald-100 text-emerald-900',
    SUSPENDED: 'bg-red-100 text-red-900',
  }

  return (
    <div className="mx-auto mt-8 max-w-4xl space-y-4">
      <h1 className="text-2xl font-semibold">Merchants</h1>
      {error && <p className="text-red-600" role="alert">{error}</p>}
      <div className="overflow-hidden rounded-lg border border-slate-200 bg-white">
        <table className="w-full text-left text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr>
              <th className="px-4 py-2 font-medium">Store</th>
              <th className="px-4 py-2 font-medium">Status</th>
              <th className="px-4 py-2 font-medium">Applied</th>
              <th className="px-4 py-2" />
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200">
            {merchants.map((merchant) => (
              <tr key={merchant.id}>
                <td className="px-4 py-2">{merchant.name}</td>
                <td className="px-4 py-2">
                  <span className={`rounded px-2 py-0.5 text-xs ${badge[merchant.status]}`}>{merchant.status.toLowerCase()}</span>
                </td>
                <td className="px-4 py-2 text-slate-500">{new Date(merchant.createdAt).toLocaleDateString('en-IN')}</td>
                <td className="px-4 py-2 text-right">
                  {merchant.status !== 'ACTIVE' && (
                    <button onClick={() => void act(merchant, 'activate')} className="rounded bg-slate-900 px-3 py-1 text-white">Activate</button>
                  )}
                  {merchant.status === 'ACTIVE' && (
                    <button onClick={() => void act(merchant, 'suspend')} className="rounded border border-red-300 px-3 py-1 text-red-700">Suspend</button>
                  )}
                </td>
              </tr>
            ))}
            {merchants.length === 0 && (
              <tr><td colSpan={4} className="px-4 py-6 text-center text-slate-500">No merchant applications yet.</td></tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  )
}
