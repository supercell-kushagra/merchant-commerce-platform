import { useAuth, type Role } from '../auth/AuthContext'

const AREA_DESCRIPTION: Record<Role, string> = {
  CUSTOMER: 'Browse products, check out from several merchants at once, and track your orders and refunds.',
  MERCHANT: 'Manage your products and stock, and accept, reject and fulfil your merchant orders.',
  ADMIN: 'Activate and suspend merchants and monitor payments, refunds and stuck workflows.',
}

export function HomePage() {
  const { user } = useAuth()
  if (!user) {
    return null
  }
  return (
    <div className="mx-auto mt-10 max-w-2xl space-y-4">
      <h1 className="text-2xl font-semibold">Welcome, {user.displayName}</h1>
      <div className="rounded-lg border border-slate-200 bg-white p-5">
        <p className="text-sm uppercase tracking-wide text-slate-500">{user.role.toLowerCase()} area</p>
        <p className="mt-2 text-slate-700">{AREA_DESCRIPTION[user.role]}</p>
        <p className="mt-4 text-sm text-slate-500">More features arrive slice by slice.</p>
      </div>
    </div>
  )
}
