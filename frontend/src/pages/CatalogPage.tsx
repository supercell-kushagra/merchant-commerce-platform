import { useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import { useAuth } from '../auth/AuthContext'
import { formatPaise } from '../lib/money'

type ProductCard = {
  id: string
  name: string
  description: string
  pricePaise: number
  merchantId: string
  merchantName: string
  available: number
}

type ProductPage = { items: ProductCard[]; page: number; size: number; totalItems: number }

const PAGE_SIZE = 12

/** Public product browsing: listed products of active merchants, newest first. */
/** Customers get an "Add to cart" button; visitors are invited to log in first. */
function AddToCart({ product }: { product: ProductCard }) {
  const { user } = useAuth()
  const [state, setState] = useState<'idle' | 'added' | 'error'>('idle')

  if (!user) {
    return <Link to="/login" className="text-sm underline">Log in to buy</Link>
  }
  if (user.role !== 'CUSTOMER' || product.available === 0) {
    return null
  }
  async function add() {
    try {
      await api(`/api/cart/items/${product.id}`, { method: 'PUT', body: { quantity: 1 } })
      setState('added')
    } catch {
      setState('error')
    }
  }
  if (state === 'added') {
    return <Link to="/cart" className="text-sm text-emerald-700 underline">In cart · view</Link>
  }
  return (
    <button onClick={() => void add()} className="rounded bg-slate-900 px-3 py-1 text-sm text-white">
      {state === 'error' ? 'Try again' : 'Add to cart'}
    </button>
  )
}

export function CatalogPage() {
  const [query, setQuery] = useState('')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState(0)
  const [result, setResult] = useState<ProductPage | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    const params = new URLSearchParams({ page: String(page), size: String(PAGE_SIZE) })
    if (search) {
      params.set('q', search)
    }
    api<ProductPage>(`/api/catalog/products?${params}`)
      .then((data) => {
        setResult(data)
        setError(null)
      })
      .catch(() => setError('Could not load products. Please try again.'))
  }, [search, page])

  function onSearch(event: FormEvent) {
    event.preventDefault()
    setPage(0)
    setSearch(query.trim())
  }

  const totalPages = result ? Math.max(1, Math.ceil(result.totalItems / PAGE_SIZE)) : 1

  return (
    <div className="mx-auto mt-8 max-w-5xl space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div>
          <h1 className="text-2xl font-semibold">Products</h1>
          <p className="text-sm text-slate-500">From every merchant on the marketplace.</p>
        </div>
        <form onSubmit={onSearch} className="flex gap-2">
          <input
            className="w-64 rounded border border-slate-300 px-3 py-2"
            placeholder="Search products"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            maxLength={100}
          />
          <button className="rounded bg-slate-900 px-4 py-2 text-white">Search</button>
        </form>
      </div>

      {error && <p className="text-red-600" role="alert">{error}</p>}
      {result && result.items.length === 0 && (
        <p className="rounded-lg border border-dashed border-slate-300 bg-white p-8 text-center text-slate-500">
          {search ? `No products match “${search}”.` : 'No products yet. Merchants are setting up shop.'}
        </p>
      )}

      <ul className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
        {result?.items.map((product) => (
          <li key={product.id} className="flex flex-col rounded-lg border border-slate-200 bg-white p-4">
            <p className="text-xs uppercase tracking-wide text-slate-500">{product.merchantName}</p>
            <h2 className="mt-1 font-medium">{product.name}</h2>
            <p className="mt-1 line-clamp-3 flex-1 text-sm text-slate-600">{product.description}</p>
            <div className="mt-3 flex items-center justify-between">
              <span className="text-lg font-semibold">{formatPaise(product.pricePaise)}</span>
              {product.available > 0 ? (
                <span className="text-sm text-emerald-700">{product.available} in stock</span>
              ) : (
                <span className="text-sm text-slate-400">Out of stock</span>
              )}
            </div>
            <div className="mt-3 flex justify-end"><AddToCart product={product} /></div>
          </li>
        ))}
      </ul>

      {result && result.totalItems > PAGE_SIZE && (
        <div className="flex items-center justify-center gap-4 text-sm">
          <button disabled={page === 0} onClick={() => setPage(page - 1)} className="rounded border px-3 py-1 disabled:opacity-40">
            Previous
          </button>
          <span>Page {page + 1} of {totalPages}</span>
          <button disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)} className="rounded border px-3 py-1 disabled:opacity-40">
            Next
          </button>
        </div>
      )}
    </div>
  )
}
