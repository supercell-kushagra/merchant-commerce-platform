import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { api, ApiError } from '../api/client'
import { formatPaise } from '../lib/money'
import { MERCHANT_ORDER_LABEL } from '../orders/merchantOrders'

type OrderSummary = {
  id: string
  status: string
  paymentStatus: string | null
  totalPaise: number
  createdAt: string
  expiresAt: string | null
}
type OrderLine = { productId: string; productName: string; unitPricePaise: number; quantity: number; lineTotalPaise: number }
type MerchantOrder = {
  id: string
  merchantId: string
  merchantName: string
  status: string
  subtotalPaise: number
  decisionDeadline: string | null
  lines: OrderLine[]
}
type Refund = { merchantOrderId: string | null; reason: string; amountPaise: number; status: 'PENDING' | 'REFUNDED' }
type Order = OrderSummary & { merchantOrders: MerchantOrder[]; refunds: Refund[] }

const REFUND_REASON: Record<string, string> = {
  MERCHANT_REJECTION: 'the seller rejected it',
  DEADLINE_REJECTION: 'the seller did not respond in time',
  ADMIN_CANCELLATION: 'it was cancelled',
  NON_FUNDING_CAPTURE: 'an extra payment was taken',
}

/** Refunds are separate from the order's status (PRD): a cancelled order may still have a refund on its way. */
function Refunds({ order }: { order: Order }) {
  if (order.refunds.length === 0) {
    return null
  }
  const seller = (id: string | null) => order.merchantOrders.find((mo) => mo.id === id)?.merchantName
  return (
    <section className="rounded-lg border border-slate-200 bg-white">
      <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-medium">Refunds</h2>
      <ul className="divide-y divide-slate-200">
        {order.refunds.map((refund, i) => (
          <li key={refund.merchantOrderId ?? `payment-${i}`} className="flex justify-between gap-4 px-4 py-2 text-sm">
            <span>
              {formatPaise(refund.amountPaise)}
              {seller(refund.merchantOrderId) && ` from ${seller(refund.merchantOrderId)}`}, because {REFUND_REASON[refund.reason] ?? 'of a change to your order'}
            </span>
            <span className={refund.status === 'REFUNDED' ? 'text-emerald-700' : 'text-amber-700'}>
              {refund.status === 'REFUNDED' ? 'Refunded' : 'Refund in progress'}
            </span>
          </li>
        ))}
      </ul>
    </section>
  )
}

const STATUS_LABEL: Record<string, string> = {
  PENDING_PAYMENT: 'Awaiting payment',
  PROCESSING: 'Paid',
  PARTIALLY_FULFILLED: 'Partly delivered',
  PARTIALLY_COMPLETED: 'Partly delivered, rest refunded',
  COMPLETED: 'Delivered',
  CANCELLED: 'Cancelled and refunded',
  EXPIRED: 'Expired',
  UNFUNDED: 'Waiting for payment',
  ...MERCHANT_ORDER_LABEL,
}

/** Paid order statuses (PRD section 8): the payment notice is no longer relevant for any of them. */
const PAID = ['PROCESSING', 'PARTIALLY_FULFILLED', 'PARTIALLY_COMPLETED', 'COMPLETED', 'CANCELLED']

/** Simulator test cards (see backend paymentsim/Scenario.java). Never real card numbers. */
const TEST_CARDS = [
  { number: '4242424242424242', label: 'Succeeds' },
  { number: '4000000000000002', label: 'Declined' },
  { number: '4000000000000119', label: 'Provider times out (payment actually went through)' },
  { number: '4000000000000259', label: 'Succeeds, webhook sent twice + a stray failure' },
  { number: '4000000000009995', label: 'Provider never answers' },
  { number: '4000000000000077', label: 'Succeeds; first refund fails, retry works' },
  { number: '4000000000005126', label: 'Succeeds; refund reply times out (refund went through)' },
  { number: '4000000000003063', label: 'Succeeds; refunds always declined' },
]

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

  const load = useCallback(
    () =>
      api<Order>(`/api/orders/${orderId}`)
        .then((o) => {
          setOrder(o)
          setError(null)
        })
        .catch((err: unknown) => setError(err instanceof ApiError && err.status === 404 ? 'Order not found.' : 'Could not load the order.')),
    [orderId],
  )

  useEffect(() => {
    void load()
  }, [load])

  // While the provider is working, check again every 2 seconds; the outcome arrives by webhook on the server.
  const waiting = order?.paymentStatus === 'IN_PROGRESS'
  useEffect(() => {
    if (!waiting) {
      return
    }
    const timer = setInterval(() => void load(), 2000)
    return () => clearInterval(timer)
  }, [waiting, load])

  if (!order) {
    return <p className="mt-16 text-center text-slate-500">{error ?? 'Loading…'}</p>
  }
  const canPay = order.status === 'PENDING_PAYMENT' && (order.paymentStatus === null || order.paymentStatus === 'FAILED')
  return (
    <div className="mx-auto mt-8 max-w-3xl space-y-4">
      <div className="flex items-end justify-between gap-4">
        <div>
          <Link to="/orders" className="text-sm text-slate-500 underline">All orders</Link>
          <h1 className="mt-1 text-2xl font-semibold">Order {order.id.slice(0, 8)}</h1>
          <p className="text-slate-600">{label(order.status)} · {formatPaise(order.totalPaise)}</p>
        </div>
        <GetHelp orderId={order.id} />
      </div>
      <PaymentStatus order={order} />
      <Refunds order={order} />
      {canPay && <PayForm orderId={order.id} retry={order.paymentStatus === 'FAILED'} onDone={() => void load()} />}
      {order.merchantOrders.map((mo) => (
        <section key={mo.id} className="rounded-lg border border-slate-200 bg-white">
          <h2 className="flex justify-between border-b border-slate-200 px-4 py-2 text-sm">
            <span className="font-medium">{mo.merchantName}</span>
            <span className="text-slate-500">
              {label(mo.status)}
              {mo.status === 'PENDING_DECISION' && mo.decisionDeadline && ` (by ${new Date(mo.decisionDeadline).toLocaleString('en-IN')})`}
            </span>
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

/**
 * Opens the support site, signed in, with this order selected. Shown only if that site is connected. The
 * address holds a pass that works once and for two minutes, so it is requested on the click, not before.
 */
function GetHelp({ orderId }: { orderId: string }) {
  const [available, setAvailable] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api<{ available: boolean }>('/api/support').then((s) => setAvailable(s.available)).catch(() => setAvailable(false))
  }, [])

  // The browser's Back button can show this page exactly as it was left: with a button that is still busy.
  useEffect(() => {
    const show = () => setBusy(false)
    window.addEventListener('pageshow', show)
    return () => window.removeEventListener('pageshow', show)
  }, [])

  async function open() {
    setBusy(true)
    setError(null)
    try {
      const { url } = await api<{ url: string }>('/api/support/handovers', { method: 'POST', body: { orderId } })
      window.location.assign(url)
    } catch {
      setError('Support could not be opened. Please try again.')
      setBusy(false)
    }
  }

  if (!available) {
    return null
  }
  return (
    <div className="shrink-0 text-right">
      <button onClick={() => void open()} disabled={busy} className="rounded border border-slate-300 bg-white px-4 py-2 text-sm hover:bg-slate-50 disabled:opacity-50">
        {busy ? 'Opening…' : 'Get help'}
      </button>
      {error && <p className="mt-1 text-sm text-red-700" role="alert">{error}</p>}
    </div>
  )
}

function Notice({ tone, children }: { tone: 'amber' | 'slate' | 'red' | 'green'; children: React.ReactNode }) {
  const styles = {
    amber: 'border-amber-200 bg-amber-50 text-amber-900',
    slate: 'border-slate-200 bg-slate-100 text-slate-700',
    red: 'border-red-200 bg-red-50 text-red-800',
    green: 'border-emerald-200 bg-emerald-50 text-emerald-900',
  }
  return <p className={`rounded border px-3 py-2 text-sm ${styles[tone]}`}>{children}</p>
}

function PaymentStatus({ order }: { order: Order }) {
  const until = order.expiresAt ? new Date(order.expiresAt).toLocaleTimeString('en-IN') : null
  if (order.status === 'EXPIRED') {
    return <Notice tone="slate">No payment was completed in time, so the reserved items went back on sale. Please check out again.</Notice>
  }
  if (order.status === 'PROCESSING') {
    return <Notice tone="green">Payment received. Each seller now accepts or rejects their part of the order.</Notice>
  }
  if (PAID.includes(order.status)) {
    return order.merchantOrders.some((mo) => mo.status === 'REJECTED' || mo.status === 'CANCELLED') ? (
      <Notice tone="slate">Parts of this order that a seller rejected or that were cancelled are refunded in full; see Refunds below.</Notice>
    ) : null
  }
  switch (order.paymentStatus) {
    case 'IN_PROGRESS':
      return <Notice tone="amber">Processing your payment…</Notice>
    case 'UNKNOWN':
      return (
        <Notice tone="amber">
          We haven't heard back from the payment provider yet. Your items stay reserved and we'll keep checking. You won't be
          charged twice.
        </Notice>
      )
    case 'FAILED':
      return <Notice tone="red">The payment failed. Your items were released; you can try again until {until}, if they're still in stock.</Notice>
    default:
      return <Notice tone="amber">Your items are reserved until {until}. Pay before then to keep them.</Notice>
  }
}

/** One Idempotency-Key per payment intent: a retry after a network error resends the same key, so it can't pay twice. */
function PayForm({ orderId, retry, onDone }: { orderId: string; retry: boolean; onDone: () => void }) {
  const [card, setCard] = useState(TEST_CARDS[0].number)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const key = useRef(crypto.randomUUID())

  async function submit(e: FormEvent) {
    e.preventDefault()
    setBusy(true)
    setError(null)
    try {
      await api(`/api/orders/${orderId}/payment-attempts`, {
        method: 'POST',
        body: { cardNumber: card },
        headers: { 'Idempotency-Key': key.current },
      })
      key.current = crypto.randomUUID()
      onDone()
    } catch (err) {
      if (err instanceof ApiError && err.status !== 0 && err.status < 500) {
        key.current = crypto.randomUUID()
        setError(err.message)
        onDone()
      } else {
        setError('Network problem. Trying again is safe: you will not be charged twice.')
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <form onSubmit={(e) => void submit(e)} className="space-y-3 rounded-lg border border-slate-200 bg-white p-4">
      <h2 className="font-medium">{retry ? 'Try paying again' : 'Pay'}</h2>
      <p className="text-sm text-slate-500">
        Demo payments: no real money moves. Pick a simulator test card to see how each situation is handled.
      </p>
      <select value={card} onChange={(e) => setCard(e.target.value)} className="w-full rounded border border-slate-300 px-2 py-2 font-mono text-sm" aria-label="Test card">
        {TEST_CARDS.map((c) => (
          <option key={c.number} value={c.number}>{c.number.replace(/(\d{4})(?=\d)/g, '$1 ')} · {c.label}</option>
        ))}
      </select>
      {error && <p className="text-sm text-red-700" role="alert">{error}</p>}
      <button disabled={busy} className="rounded bg-slate-900 px-5 py-2 text-white disabled:opacity-50">
        {busy ? 'Paying…' : 'Pay now'}
      </button>
    </form>
  )
}
