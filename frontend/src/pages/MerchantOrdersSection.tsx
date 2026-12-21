import { useCallback, useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'
import { MERCHANT_ORDER_LABEL, summary, type MerchantOrder } from '../orders/merchantOrders'

type Action = 'accept' | 'reject' | 'ship' | 'deliver'

/** The next step the seller can take, per status. Nothing is offered once an order is closed or delivered. */
const NEXT: Record<string, { action: Action; label: string }[]> = {
  PENDING_DECISION: [
    { action: 'accept', label: 'Accept' },
    { action: 'reject', label: 'Reject' },
  ],
  ACCEPTED: [{ action: 'ship', label: 'Mark shipped' }],
  SHIPPED: [{ action: 'deliver', label: 'Mark delivered' }],
}

/**
 * Paid orders for this store. A conflict (409) means something else got there first, such as the
 * deadline or an administrator, so the list is reloaded to show what actually happened.
 */
export function MerchantOrdersSection({ onStockChanged }: { onStockChanged: () => void }) {
  const [orders, setOrders] = useState<MerchantOrder[]>([])
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState<string | null>(null)

  const load = useCallback(() => {
    api<MerchantOrder[]>('/api/merchant/orders')
      .then(setOrders)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load orders'))
  }, [])

  useEffect(load, [load])

  async function act(order: MerchantOrder, action: Action) {
    if (action === 'reject' && !window.confirm('Reject this order? The customer is refunded in full and the stock goes back on sale.')) {
      return
    }
    setBusy(order.id)
    try {
      await api(`/api/merchant/orders/${order.id}/${action}`, { method: 'POST' })
      setError(null)
      if (action === 'reject') {
        onStockChanged()
      }
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Action failed')
    } finally {
      setBusy(null)
      load()
    }
  }

  return (
    <section className="rounded-lg border border-slate-200 bg-white">
      <h2 className="border-b border-slate-200 px-5 py-3 font-medium">Orders ({orders.length})</h2>
      {error && <p className="px-5 pt-3 text-sm text-red-600" role="alert">{error}</p>}
      {orders.length === 0 && <p className="px-5 py-6 text-sm text-slate-500">No paid orders yet.</p>}
      <ul className="divide-y divide-slate-200">
        {orders.map((order) => (
          <li key={order.id} className="flex flex-wrap items-center justify-between gap-4 px-5 py-4">
            <div>
              <p className="text-sm">{summary(order)}</p>
              <p className="text-xs text-slate-500">
                Order {order.id.slice(0, 8)} · {MERCHANT_ORDER_LABEL[order.status] ?? order.status}
                {order.status === 'PENDING_DECISION' && ` · respond by ${new Date(order.decisionDeadline).toLocaleString('en-IN')}`}
                {order.rejectionReason === 'DEADLINE' && ' · no response before the deadline'}
              </p>
            </div>
            <div className="flex gap-2">
              {(NEXT[order.status] ?? []).map(({ action, label }) => (
                <button
                  key={action}
                  disabled={busy === order.id}
                  onClick={() => void act(order, action)}
                  className={
                    action === 'reject'
                      ? 'rounded border border-red-300 px-3 py-1 text-sm text-red-700 disabled:opacity-50'
                      : 'rounded bg-slate-900 px-3 py-1 text-sm text-white disabled:opacity-50'
                  }
                >
                  {label}
                </button>
              ))}
            </div>
          </li>
        ))}
      </ul>
    </section>
  )
}
