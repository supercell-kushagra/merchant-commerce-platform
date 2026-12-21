import { useCallback, useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api, ApiError } from '../api/client'
import { ProductPhoto } from '../components/ProductPhoto'
import { formatPaise } from '../lib/money'

type CartLine = {
  productId: string
  name: string
  unitPricePaise: number
  quantity: number
  lineTotalPaise: number
  available: number
  purchasable: boolean
  imageKey: string | null
}
type CartGroup = { merchantId: string; merchantName: string; lines: CartLine[]; subtotalPaise: number }
type Cart = { groups: CartGroup[]; totalPaise: number }
type CheckoutResponse = { orderId: string }

/**
 * The checkout button sends the prices shown on this page. The server compares them with today's
 * prices and refuses if anything changed, so the customer never pays a price they didn't see.
 *
 * One Idempotency-Key per "place order" intent: if the request times out and the customer clicks
 * again, the SAME key is sent, so the server returns the original order instead of creating a second.
 * The key is replaced only when the cart changes or the server asks for a review.
 */
export function CartPage() {
  const navigate = useNavigate()
  const [cart, setCart] = useState<Cart | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [placing, setPlacing] = useState(false)
  const checkoutKey = useRef<string>(crypto.randomUUID())

  const load = useCallback(
    () =>
      api<Cart>('/api/cart')
        .then(setCart)
        .catch(() => setError('Could not load your cart.')),
    [],
  )

  useEffect(() => {
    void load()
  }, [load])

  async function change(productId: string, quantity: number) {
    try {
      const updated = quantity === 0
        ? await api<Cart>(`/api/cart/items/${productId}`, { method: 'DELETE' })
        : await api<Cart>(`/api/cart/items/${productId}`, { method: 'PUT', body: { quantity } })
      setCart(updated)
      checkoutKey.current = crypto.randomUUID()
      setError(null)
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not update the cart.')
    }
  }

  async function placeOrder() {
    if (!cart) {
      return
    }
    const lines = cart.groups.flatMap((g) => g.lines)
      .filter((l) => l.purchasable)
      .map((l) => ({ productId: l.productId, quantity: l.quantity, unitPricePaise: l.unitPricePaise }))
    setPlacing(true)
    setError(null)
    try {
      const order = await api<CheckoutResponse>('/api/checkouts', {
        method: 'POST',
        body: { lines },
        headers: { 'Idempotency-Key': checkoutKey.current },
      })
      navigate(`/orders/${order.orderId}`)
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        // The server refused for a reason the customer must see (price changed, sold out...):
        // show today's cart, and use a new key for the next, reviewed attempt.
        setError(err.message)
        checkoutKey.current = crypto.randomUUID()
        void load()
      } else {
        // Network or server trouble: keep the SAME key so clicking again is safe.
        setError(err instanceof ApiError ? err.message : 'Network problem. Clicking again is safe: you will not be charged twice.')
      }
    } finally {
      setPlacing(false)
    }
  }

  if (!cart) {
    return <p className="mt-16 text-center text-slate-500">{error ?? 'Loading…'}</p>
  }
  const empty = cart.groups.length === 0
  const blocked = cart.groups.some((g) => g.lines.some((l) => !l.purchasable || l.quantity > l.available))

  return (
    <div className="mx-auto mt-8 max-w-3xl space-y-4">
      <h1 className="text-2xl font-semibold">Your cart</h1>
      {error && <p className="rounded border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-800" role="alert">{error}</p>}
      {empty && (
        <p className="rounded-lg border border-dashed border-slate-300 bg-white p-8 text-center text-slate-500">
          Your cart is empty. <Link to="/" className="underline">Browse products</Link>
        </p>
      )}

      {cart.groups.map((group) => (
        <section key={group.merchantId} className="rounded-lg border border-slate-200 bg-white">
          <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-medium text-slate-600">
            Sold by {group.merchantName}
          </h2>
          <ul className="divide-y divide-slate-200">
            {group.lines.map((line) => (
              <li key={line.productId} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                <div className="flex items-center gap-3">
                  <ProductPhoto imageKey={line.imageKey} name={line.name} className="!w-14 shrink-0" />
                  <div>
                  <p className="font-medium">{line.name}</p>
                  <p className="text-sm text-slate-500">{formatPaise(line.unitPricePaise)} each</p>
                  {!line.purchasable && <p className="text-sm text-red-700">No longer available. Please remove it.</p>}
                  {line.purchasable && line.quantity > line.available && (
                    <p className="text-sm text-red-700">Only {line.available} left in stock.</p>
                  )}
                  </div>
                </div>
                <div className="flex items-center gap-3">
                  <select
                    value={line.quantity}
                    onChange={(e) => void change(line.productId, Number(e.target.value))}
                    className="rounded border border-slate-300 px-2 py-1"
                    aria-label={`Quantity of ${line.name}`}
                  >
                    {Array.from({ length: 10 }, (_, i) => i + 1).map((n) => <option key={n} value={n}>{n}</option>)}
                  </select>
                  <span className="w-24 text-right font-medium">{formatPaise(line.lineTotalPaise)}</span>
                  <button onClick={() => void change(line.productId, 0)} className="text-sm text-slate-500 underline">Remove</button>
                </div>
              </li>
            ))}
          </ul>
          <p className="border-t border-slate-200 px-4 py-2 text-right text-sm text-slate-600">
            Subtotal {formatPaise(group.subtotalPaise)}
          </p>
        </section>
      ))}

      {!empty && (
        <div className="flex items-center justify-between rounded-lg border border-slate-200 bg-white px-4 py-3">
          <span className="text-lg font-semibold">Total {formatPaise(cart.totalPaise)}</span>
          <button
            onClick={() => void placeOrder()}
            disabled={placing || blocked}
            className="rounded bg-slate-900 px-5 py-2 text-white disabled:opacity-50"
          >
            {placing ? 'Placing order…' : 'Place order'}
          </button>
        </div>
      )}
    </div>
  )
}
