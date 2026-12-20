import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, ApiError } from '../api/client'
import { formatPaise } from '../lib/money'

type OrderSummary = { id: string; status: string; totalPaise: number; createdAt: string; expiresAt: string }
type OrderLine = { productId: string; productName: string; unitPricePaise: number; quantity: number; lineTotalPaise: number }
type MerchantOrder = { id: string; merchantId: string; merchantName: string; status: string; subtotalPaise: number; lines: OrderLine[] }
type Order = OrderSummary & { merchantOrders: MerchantOrder[] }

const STATUS_LABEL: Record<string, string> = {
  PENDING_PAYMENT: 'Awaiting payment',
  EXPIRED: 'Expired',
  UNFUNDED: 'Waiting for payment',
}

function label(status: string): string {
  return STATUS_LABEL[status] ?? status
}

export function OrdersPage() {
  const [orders, setOrders] = useState<OrderSummary[] | null>(null)

  useEffect(() => {
    api<OrderSummary[]>('/api/orders').then(setOrders).catch(() => setOrders([]))
  }, [])

  return (
    <div className="mx-auto mt-8 max-w-3xl space-y-4">
      <h1 className="text-2xl font-semibold">Your orders</h1>
      {orders?.length === 0 && <p className="text-slate-500">No orders yet.</p>}
      <ul className="divide-y divide-slate-200 rounded-lg border border-slate-200 bg-white">
        {orders?.map((order) => (
          <li key={order.id}>
            <Link to={`/orders/${order.id}`} className="flex items-center justify-between px-4 py-3 hover:bg-slate-50">
              <span className="text-sm text-slate-500">{new Date(order.createdAt).toLocaleString('en-IN')}</span>
              <span className="text-sm">{label(order.status)}</span>
              <span className="font-medium">{formatPaise(order.totalPaise)}</span>
            </Link>
          </li>
        ))}
      </ul>
    </div>
  )
}

export function OrderDetailPage() {
  const { orderId } = useParams()
  const [order, setOrder] = useState<Order | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api<Order>(`/api/orders/${orderId}`)
      .then(setOrder)
      .catch((err: unknown) => setError(err instanceof ApiError && err.status === 404 ? 'Order not found.' : 'Could not load the order.'))
  }, [orderId])

  if (!order) {
    return <p className="mt-16 text-center text-slate-500">{error ?? 'Loading…'}</p>
  }
  return (
    <div className="mx-auto mt-8 max-w-3xl space-y-4">
      <div>
        <Link to="/orders" className="text-sm text-slate-500 underline">All orders</Link>
        <h1 className="mt-1 text-2xl font-semibold">Order {order.id.slice(0, 8)}</h1>
        <p className="text-slate-600">{label(order.status)} · {formatPaise(order.totalPaise)}</p>
      </div>
      {order.status === 'PENDING_PAYMENT' && (
        <p className="rounded border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
          Your items are reserved until {new Date(order.expiresAt).toLocaleTimeString('en-IN')}. Payment arrives in the
          next release of this demo; until then the reservation is released automatically when the time runs out.
        </p>
      )}
      {order.status === 'EXPIRED' && (
        <p className="rounded border border-slate-200 bg-slate-100 px-3 py-2 text-sm text-slate-700">
          No payment was made in time, so the reserved items went back on sale.
        </p>
      )}
      {order.merchantOrders.map((mo) => (
        <section key={mo.id} className="rounded-lg border border-slate-200 bg-white">
          <h2 className="flex justify-between border-b border-slate-200 px-4 py-2 text-sm">
            <span className="font-medium">{mo.merchantName}</span>
            <span className="text-slate-500">{label(mo.status)}</span>
          </h2>
          <ul className="divide-y divide-slate-200">
            {mo.lines.map((line) => (
              <li key={line.productId} className="flex justify-between px-4 py-2 text-sm">
                <span>{line.quantity} × {line.productName} <span className="text-slate-500">at {formatPaise(line.unitPricePaise)}</span></span>
                <span>{formatPaise(line.lineTotalPaise)}</span>
              </li>
            ))}
          </ul>
          <p className="border-t border-slate-200 px-4 py-2 text-right text-sm text-slate-600">Subtotal {formatPaise(mo.subtotalPaise)}</p>
        </section>
      ))}
    </div>
  )
}
