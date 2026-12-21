import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { api, ApiError } from '../api/client'
import { formatPaise, paiseToRupeeInput, parseRupees } from '../lib/money'
import { MerchantOrdersSection } from './MerchantOrdersSection'

type Store = { id: string; name: string; status: 'PENDING' | 'ACTIVE' | 'SUSPENDED' }

type OwnProduct = {
  id: string
  name: string
  description: string
  pricePaise: number
  listed: boolean
  onHand: number
  reserved: number
  available: number
}

const STATUS_NOTE: Record<Store['status'], string> = {
  PENDING: 'Your store is waiting for an administrator. Add products now; customers see them after activation.',
  ACTIVE: 'Your store is live. Listed products are visible to customers.',
  SUSPENDED: 'Your store is suspended by an administrator. Customers cannot see your products.',
}

const STATUS_STYLE: Record<Store['status'], string> = {
  PENDING: 'border-amber-200 bg-amber-50 text-amber-900',
  ACTIVE: 'border-emerald-200 bg-emerald-50 text-emerald-900',
  SUSPENDED: 'border-red-200 bg-red-50 text-red-900',
}

function message(err: unknown): string {
  return err instanceof ApiError ? err.message : 'Something went wrong. Please try again.'
}

/** Product form used for both "add" and "edit". Prices are typed in rupees and sent as paise. */
function ProductForm({ initial, submitLabel, onSubmit, onCancel }: {
  initial?: OwnProduct
  submitLabel: string
  onSubmit: (body: { name: string; description: string; pricePaise: number; listed: boolean }) => Promise<void>
  onCancel?: () => void
}) {
  const [name, setName] = useState(initial?.name ?? '')
  const [description, setDescription] = useState(initial?.description ?? '')
  const [price, setPrice] = useState(initial ? paiseToRupeeInput(initial.pricePaise) : '')
  const [listed, setListed] = useState(initial?.listed ?? true)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  async function submit(event: FormEvent) {
    event.preventDefault()
    const pricePaise = parseRupees(price)
    if (pricePaise === null || pricePaise < 1) {
      setError('Enter a price like 499 or 499.50')
      return
    }
    setBusy(true)
    setError(null)
    try {
      await onSubmit({ name, description, pricePaise, listed })
      if (!initial) {
        setName('')
        setDescription('')
        setPrice('')
        setListed(true)
      }
    } catch (err) {
      setError(message(err))
    } finally {
      setBusy(false)
    }
  }

  const input = 'mt-1 w-full rounded border border-slate-300 px-3 py-2'
  return (
    <form onSubmit={submit} className="grid gap-3 sm:grid-cols-2">
      <label className="text-sm">
        Name
        <input className={input} value={name} onChange={(e) => setName(e.target.value)} required maxLength={120} />
      </label>
      <label className="text-sm">
        Price (₹)
        <input className={input} value={price} onChange={(e) => setPrice(e.target.value)} required inputMode="decimal" placeholder="499.00" />
      </label>
      <label className="text-sm sm:col-span-2">
        Description
        <textarea className={input} value={description} onChange={(e) => setDescription(e.target.value)} maxLength={2000} rows={2} />
      </label>
      <label className="flex items-center gap-2 text-sm">
        <input type="checkbox" checked={listed} onChange={(e) => setListed(e.target.checked)} />
        Listed (visible to customers)
      </label>
      <div className="flex justify-end gap-2">
        {onCancel && <button type="button" onClick={onCancel} className="rounded border px-3 py-2 text-sm">Cancel</button>}
        <button disabled={busy} className="rounded bg-slate-900 px-4 py-2 text-sm text-white disabled:opacity-50">{submitLabel}</button>
      </div>
      {error && <p className="text-sm text-red-600 sm:col-span-2" role="alert">{error}</p>}
    </form>
  )
}

/** Adds or removes units. Sends a change (+5, -2), never an absolute number, so concurrent changes add up. */
function StockAdjuster({ product, onChanged }: { product: OwnProduct; onChanged: () => void }) {
  const [delta, setDelta] = useState('')
  const [error, setError] = useState<string | null>(null)

  async function submit(event: FormEvent) {
    event.preventDefault()
    const value = Number(delta)
    if (!Number.isInteger(value) || value === 0) {
      setError('Enter a whole number, e.g. 10 or -2')
      return
    }
    try {
      await api(`/api/merchant/products/${product.id}/stock-adjustments`, {
        method: 'POST',
        body: { delta: value, reason: value > 0 ? 'Restock' : 'Stock correction' },
      })
      setDelta('')
      setError(null)
      onChanged()
    } catch (err) {
      setError(message(err))
    }
  }

  return (
    <form onSubmit={submit} className="flex items-center gap-2">
      <input
        className="w-20 rounded border border-slate-300 px-2 py-1 text-sm"
        value={delta}
        onChange={(e) => setDelta(e.target.value)}
        placeholder="+10"
        aria-label={`Stock change for ${product.name}`}
      />
      <button className="rounded border border-slate-300 px-2 py-1 text-sm">Apply</button>
      {error && <span className="text-xs text-red-600" role="alert">{error}</span>}
    </form>
  )
}

export function MerchantDashboard() {
  const [store, setStore] = useState<Store | null>(null)
  const [products, setProducts] = useState<OwnProduct[]>([])
  const [editing, setEditing] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  const load = useCallback(
    () =>
      Promise.all([api<Store>('/api/merchant/store'), api<OwnProduct[]>('/api/merchant/products')])
        .then(([storeData, productData]) => {
          setStore(storeData)
          setProducts(productData)
        })
        .catch((err: unknown) => setError(message(err))),
    [],
  )

  useEffect(() => {
    void load()
  }, [load])

  return (
    <div className="mx-auto mt-8 max-w-5xl space-y-6">
      <div>
        <h1 className="text-2xl font-semibold">{store?.name ?? 'Your store'}</h1>
        {store && (
          <p className={`mt-2 rounded border px-3 py-2 text-sm ${STATUS_STYLE[store.status]}`}>
            <strong>{store.status.toLowerCase()}</strong>: {STATUS_NOTE[store.status]}
          </p>
        )}
        {error && <p className="mt-2 text-red-600" role="alert">{error}</p>}
      </div>

      <MerchantOrdersSection onStockChanged={() => void load()} />

      <section className="rounded-lg border border-slate-200 bg-white p-5">
        <h2 className="mb-3 font-medium">Add a product</h2>
        <ProductForm
          submitLabel="Add product"
          onSubmit={async (body) => {
            await api('/api/merchant/products', { method: 'POST', body })
            await load()
          }}
        />
      </section>

      <section className="rounded-lg border border-slate-200 bg-white">
        <h2 className="border-b border-slate-200 px-5 py-3 font-medium">Your products ({products.length})</h2>
        {products.length === 0 && <p className="px-5 py-6 text-sm text-slate-500">No products yet.</p>}
        <ul className="divide-y divide-slate-200">
          {products.map((product) => (
            <li key={product.id} className="px-5 py-4">
              {editing === product.id ? (
                <ProductForm
                  initial={product}
                  submitLabel="Save"
                  onCancel={() => setEditing(null)}
                  onSubmit={async (body) => {
                    await api(`/api/merchant/products/${product.id}`, { method: 'PUT', body })
                    setEditing(null)
                    await load()
                  }}
                />
              ) : (
                <div className="flex flex-wrap items-center justify-between gap-4">
                  <div>
                    <p className="font-medium">
                      {product.name}{' '}
                      {!product.listed && <span className="ml-1 rounded bg-slate-100 px-2 py-0.5 text-xs text-slate-600">unlisted</span>}
                    </p>
                    <p className="text-sm text-slate-500">
                      {formatPaise(product.pricePaise)} · {product.onHand} on hand · {product.reserved} reserved ·{' '}
                      <span className="font-medium text-slate-700">{product.available} available</span>
                    </p>
                  </div>
                  <div className="flex items-center gap-3">
                    <StockAdjuster product={product} onChanged={() => void load()} />
                    <button onClick={() => setEditing(product.id)} className="text-sm underline">Edit</button>
                  </div>
                </div>
              )}
            </li>
          ))}
        </ul>
      </section>
    </div>
  )
}
