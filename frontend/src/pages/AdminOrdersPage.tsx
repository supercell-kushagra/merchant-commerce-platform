import { useCallback, useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'
import { summary, type MerchantOrder } from '../orders/merchantOrders'
import { OrderActivity } from '../orders/OrderActivity'

/**
 * Accepted orders that have not shipped yet: the only ones an administrator may cancel. A cancellation
 * is audited, refunds the customer in full and puts the stock back. If the seller ships first, the
 * server answers 409 and nothing is cancelled.
 */
export function AdminOrdersPage() {
  const [orders, setOrders] = useState<MerchantOrder[]>([])
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState<string | null>(null)

  const load = useCallback(() => {
    api<MerchantOrder[]>('/api/admin/merchant-orders?status=ACCEPTED')
      .then(setOrders)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load orders'))
  }, [])

  useEffect(load, [load])

  async function cancel(order: MerchantOrder) {
    if (!window.confirm(`Cancel ${order.merchantName}'s order ${order.id.slice(0, 8)}? The customer is refunded in full.`)) {
      return
    }
    try {
      await api(`/api/admin/merchant-orders/${order.id}/cancel`, { method: 'POST' })
      setError(null)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Cancellation failed')
    } finally {
      load()
    }
  }

  return (
    <div className="mx-auto mt-8 max-w-4xl space-y-4">
      <h1 className="text-2xl font-semibold">Accepted orders</h1>
      <p className="text-sm text-slate-600">Accepted but not yet shipped. Cancelling is recorded in the audit log.</p>
      {error && <p className="text-red-600" role="alert">{error}</p>}
      <ul className="divide-y divide-slate-200 rounded-lg border border-slate-200 bg-white">
        {orders.map((order) => (
          <li key={order.id} className="flex flex-wrap items-center justify-between gap-4 px-4 py-3">
            <div>
              <p className="text-sm font-medium">{order.merchantName}</p>
              <p className="text-sm text-slate-600">{summary(order)}</p>
              <p className="text-xs text-slate-500">Order {order.id.slice(0, 8)} · placed {new Date(order.createdAt).toLocaleString('en-IN')}</p>
            </div>
            <div className="flex items-center gap-3">
              <button onClick={() => setOpen(open === order.id ? null : order.id)} className="text-sm underline">
                {open === order.id ? 'Hide activity' : 'Activity'}
              </button>
              <button onClick={() => void cancel(order)} className="rounded border border-red-300 px-3 py-1 text-sm text-red-700">Cancel</button>
            </div>
            {open === order.id && (
              <div className="w-full rounded bg-slate-50 p-2">
                <OrderActivity customerOrderId={order.customerOrderId} />
              </div>
            )}
          </li>
        ))}
        {orders.length === 0 && <li className="px-4 py-6 text-center text-sm text-slate-500">No accepted orders waiting to ship.</li>}
      </ul>
    </div>
  )
}
