import { useCallback, useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'
import { formatPaise } from '../lib/money'
import { OrderActivity } from '../orders/OrderActivity'

type Attempt = {
  id: string
  status: 'IN_PROGRESS' | 'UNKNOWN' | 'SUCCEEDED' | 'FAILED'
  amountPaise: number
  byAdmin: boolean
  failureReason: string | null
  createdAt: string
}
type Obligation = {
  id: string
  triggerType: string
  customerOrderId: string
  amountPaise: number
  status: 'OUTSTANDING' | 'REFUNDED'
  failedAttempts: number
  nextAttemptAt: string
  escalatedAt: string | null
  attempts: Attempt[]
}
type View = 'ATTENTION' | 'OUTSTANDING' | 'REFUNDED'

const VIEW_LABEL: Record<View, string> = { ATTENTION: 'Needs attention', OUTSTANDING: 'Outstanding', REFUNDED: 'Refunded' }

/**
 * Refunds the system owes (PRD section 6). Admins can retry an existing obligation or ask the provider
 * about an UNKNOWN attempt. They cannot create a refund, change its amount or close it unpaid: the API
 * has no such operation.
 */
export function AdminRefundsPage() {
  const [view, setView] = useState<View>('ATTENTION')
  const [obligations, setObligations] = useState<Obligation[]>([])
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [open, setOpen] = useState<string | null>(null)

  const load = useCallback(() => {
    api<Obligation[]>(`/api/admin/refunds?status=${view}`)
      .then(setObligations)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load refunds'))
  }, [view])

  useEffect(load, [load])

  async function act(obligation: Obligation, action: 'retries' | 'reconciliation-requests') {
    setBusy(obligation.id)
    try {
      await api(`/api/admin/refunds/${obligation.id}/${action}`, { method: 'POST' })
      setError(null)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Action failed')
    } finally {
      setBusy(null)
      load()
    }
  }

  return (
    <div className="mx-auto mt-8 max-w-4xl space-y-4">
      <h1 className="text-2xl font-semibold">Refunds</h1>
      <div className="flex gap-2 text-sm">
        {(Object.keys(VIEW_LABEL) as View[]).map((v) => (
          <button
            key={v}
            onClick={() => setView(v)}
            className={v === view ? 'rounded bg-slate-900 px-3 py-1 text-white' : 'rounded border border-slate-300 px-3 py-1'}
          >
            {VIEW_LABEL[v]}
          </button>
        ))}
      </div>
      {error && <p className="text-red-600" role="alert">{error}</p>}
      <ul className="space-y-3">
        {obligations.map((o) => {
          const unresolved = o.attempts.some((a) => a.status === 'IN_PROGRESS' || a.status === 'UNKNOWN')
          const unknown = o.attempts.some((a) => a.status === 'UNKNOWN')
          return (
            <li key={o.id} className="rounded-lg border border-slate-200 bg-white p-4">
              <div className="flex flex-wrap items-center justify-between gap-3">
                <div>
                  <p className="font-medium">
                    {formatPaise(o.amountPaise)} · {o.triggerType.replaceAll('_', ' ').toLowerCase()}
                    {o.escalatedAt && <span className="ml-2 rounded bg-red-100 px-2 py-0.5 text-xs text-red-900">escalated</span>}
                  </p>
                  <p className="text-xs text-slate-500">
                    Order {o.customerOrderId.slice(0, 8)} · {o.status.toLowerCase()} · {o.failedAttempts} failed attempt(s)
                    {o.status === 'OUTSTANDING' && !o.escalatedAt && !unresolved && ` · next try ${new Date(o.nextAttemptAt).toLocaleTimeString('en-IN')}`}
                  </p>
                </div>
                <div className="flex gap-2">
                  {unknown && (
                    <button disabled={busy === o.id} onClick={() => void act(o, 'reconciliation-requests')} className="rounded border border-slate-300 px-3 py-1 text-sm disabled:opacity-50">
                      Check with provider
                    </button>
                  )}
                  <button onClick={() => setOpen(open === o.id ? null : o.id)} className="text-sm underline">
                    {open === o.id ? 'Hide activity' : 'Activity'}
                  </button>
                  {o.status === 'OUTSTANDING' && !unresolved && (
                    <button disabled={busy === o.id} onClick={() => void act(o, 'retries')} className="rounded bg-slate-900 px-3 py-1 text-sm text-white disabled:opacity-50">
                      Retry now
                    </button>
                  )}
                </div>
              </div>
              {open === o.id && (
                <div className="mt-2 rounded bg-slate-50 p-2">
                  <OrderActivity customerOrderId={o.customerOrderId} />
                </div>
              )}
              {o.attempts.length > 0 && (
                <ol className="mt-2 space-y-0.5 text-xs text-slate-600">
                  {o.attempts.map((a, i) => (
                    <li key={a.id}>
                      #{i + 1} {a.status.toLowerCase()} · {new Date(a.createdAt).toLocaleString('en-IN')}
                      {a.byAdmin && ' · by an admin'}
                      {a.failureReason && ` · ${a.failureReason}`}
                    </li>
                  ))}
                </ol>
              )}
            </li>
          )
        })}
        {obligations.length === 0 && <li className="rounded-lg border border-slate-200 bg-white px-4 py-6 text-center text-sm text-slate-500">Nothing here.</li>}
      </ul>
    </div>
  )
}
