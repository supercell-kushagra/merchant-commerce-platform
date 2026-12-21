import type { ReactNode } from 'react'
import { BrowserRouter, Link, NavLink, Navigate, Route, Routes } from 'react-router'
import { AuthProvider, useAuth, type Role } from './auth/AuthContext'
import { AdminDashboardPage } from './pages/AdminDashboardPage'
import { AdminMerchantsPage } from './pages/AdminMerchantsPage'
import { AdminOrdersPage } from './pages/AdminOrdersPage'
import { AdminEventsPage } from './pages/AdminEventsPage'
import { AdminRefundsPage } from './pages/AdminRefundsPage'
import { AuthPage } from './pages/AuthPage'
import { CartPage } from './pages/CartPage'
import { CatalogPage } from './pages/CatalogPage'
import { MerchantDashboard } from './pages/MerchantDashboard'
import { OrderDetailPage, OrdersPage } from './pages/OrdersPage'
import { SellPage } from './pages/SellPage'

/** Client-side guard for convenience only; the server enforces every role check itself. */
function RequireRole({ role, children }: { role: Role; children: ReactNode }) {
  const { user, loading } = useAuth()
  if (loading) {
    return <p className="mt-16 text-center text-slate-500">Loading…</p>
  }
  if (!user) {
    return <Navigate to="/login" replace />
  }
  return user.role === role ? children : <Navigate to="/" replace />
}

function Header() {
  const { user, logout } = useAuth()
  const link = ({ isActive }: { isActive: boolean }) => (isActive ? 'font-medium text-slate-900' : 'text-slate-600 hover:text-slate-900')
  return (
    <header className="border-b border-slate-200 bg-white">
      <div className="mx-auto flex max-w-5xl items-center justify-between px-4 py-3">
        <nav className="flex items-center gap-5 text-sm">
          <Link to="/" className="text-base font-semibold">Merchant Commerce</Link>
          <NavLink to="/" end className={link}>Products</NavLink>
          {user?.role === 'CUSTOMER' && <NavLink to="/cart" className={link}>Cart</NavLink>}
          {user?.role === 'CUSTOMER' && <NavLink to="/orders" className={link}>My orders</NavLink>}
          {user?.role === 'MERCHANT' && <NavLink to="/merchant" className={link}>My store</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin" end className={link}>Dashboard</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin/merchants" className={link}>Merchants</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin/orders" className={link}>Orders</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin/refunds" className={link}>Refunds</NavLink>}
          {user?.role === 'ADMIN' && <NavLink to="/admin/events" className={link}>Events</NavLink>}
        </nav>
        <div className="flex items-center gap-3 text-sm">
          {user ? (
            <>
              {user.demo && <span className="rounded-full bg-amber-100 px-2 py-0.5 text-xs font-medium text-amber-900">Demo account</span>}
              <span className="text-slate-600">{user.demo ? user.displayName : user.email}</span>
              <button onClick={() => void logout()} className="rounded border border-slate-300 px-3 py-1">Log out</button>
            </>
          ) : (
            <>
              <Link to="/sell" className="text-slate-600 hover:text-slate-900">Sell with us</Link>
              <Link to="/login" className="rounded border border-slate-300 px-3 py-1">Log in</Link>
            </>
          )}
        </div>
      </div>
    </header>
  )
}

export default function App() {
  return (
    <AuthProvider>
      <BrowserRouter>
        <div className="min-h-screen bg-slate-50 pb-16 text-slate-900">
          <Header />
          <main className="px-4">
            <Routes>
              <Route path="/" element={<CatalogPage />} />
              <Route path="/login" element={<AuthPage mode="login" />} />
              <Route path="/register" element={<AuthPage mode="register" />} />
              <Route path="/sell" element={<SellPage />} />
              <Route path="/cart" element={<RequireRole role="CUSTOMER"><CartPage /></RequireRole>} />
              <Route path="/orders" element={<RequireRole role="CUSTOMER"><OrdersPage /></RequireRole>} />
              <Route path="/orders/:orderId" element={<RequireRole role="CUSTOMER"><OrderDetailPage /></RequireRole>} />
              <Route path="/merchant" element={<RequireRole role="MERCHANT"><MerchantDashboard /></RequireRole>} />
              <Route path="/admin" element={<RequireRole role="ADMIN"><AdminDashboardPage /></RequireRole>} />
              <Route path="/admin/merchants" element={<RequireRole role="ADMIN"><AdminMerchantsPage /></RequireRole>} />
              <Route path="/admin/orders" element={<RequireRole role="ADMIN"><AdminOrdersPage /></RequireRole>} />
              <Route path="/admin/refunds" element={<RequireRole role="ADMIN"><AdminRefundsPage /></RequireRole>} />
              <Route path="/admin/events" element={<RequireRole role="ADMIN"><AdminEventsPage /></RequireRole>} />
              <Route path="*" element={<Navigate to="/" replace />} />
            </Routes>
          </main>
        </div>
      </BrowserRouter>
    </AuthProvider>
  )
}
