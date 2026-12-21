import { useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'

type Activity = { eventId: string; eventType: string; occurredAt: string; details: Record<string, unknown> }

/**
 * An order's history for admins, built from Kafka events (backend ops module). It reflects events
 * already consumed, so it can lag the order by a second or two.
 */
export function OrderActivity({ customerOrderId }: { customerOrderId: string }) {
  const [items, setItems] = useState<Activity[] | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api<Activity[]>(`/api/admin/orders/${customerOrderId}/activity`)
      .then(setItems)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load activity'))
  }, [customerOrderId])

  if (error) {
    return <p className="text-xs text-red-600">{error}</p>
  }
  if (!items) {
    return <p className="text-xs text-slate-500">Loading…</p>
  }
  if (items.length === 0) {
    return <p className="text-xs text-slate-500">No events recorded yet.</p>
  }
  return (
    <ol className="space-y-0.5 text-xs text-slate-600">
      {items.map((item) => (
        <li key={item.eventId}>
          <span className="font-mono">{new Date(item.occurredAt).toLocaleTimeString('en-IN')}</span>{' '}
          {item.eventType.replaceAll('_', ' ').toLowerCase()}
          {typeof item.details.customerOrderStatus === 'string' && ` → order ${item.details.customerOrderStatus.toLowerCase()}`}
          {typeof item.details.reason === 'string' && ` · ${item.details.reason}`}
        </li>
      ))}
    </ol>
  )
}
