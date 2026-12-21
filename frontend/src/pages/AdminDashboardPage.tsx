import { useCallback, useEffect, useState } from 'react'
import { Link } from 'react-router'
import { api, ApiError } from '../api/client'
import { formatPaise } from '../lib/money'

type DailyTotal = { date: string; paidOrders: number; paidValuePaise: number }

type Dashboard = {
  timeZone: string
  daily: DailyTotal[]
  customerOrders: Record<string, number>
  merchantOrders: Record<string, number>
  stores: Record<'PENDING' | 'ACTIVE' | 'SUSPENDED', number>
  payments: { unknown: number; needingAttention: number }
  refunds: { outstanding: number; needingAttention: number; refundedPaise: number }
  events: { backlog: number; failing: number; deadLetters: number }
}

const SERIES = '#257de0'
const GRID = '#e7e7e7'

const dayLabel = (date: string, options: Intl.DateTimeFormatOptions) =>
  new Date(`${date}T00:00:00`).toLocaleDateString('en-IN', options)

function sum(days: DailyTotal[], field: 'paidOrders' | 'paidValuePaise'): number {
  return days.reduce((total, day) => total + day[field], 0)
}

function Tile({ label, value, note }: { label: string; value: string; note?: string }) {
  return (
    <div className="rounded-xl border border-slate-200 bg-white p-4">
      <p className="text-xs font-medium uppercase tracking-wide text-slate-500">{label}</p>
      <p className="mt-1 text-2xl font-semibold tabular-nums">{value}</p>
      {note && <p className="mt-0.5 text-xs text-slate-500">{note}</p>}
    </div>
  )
}

/** "Rounds" a maximum up to a tidy axis top: 1, 2 or 5 times a power of ten. */
function niceCeiling(value: number): number {
  if (value <= 0) {
    return 1
  }
  const power = 10 ** Math.floor(Math.log10(value))
  return ([1, 2, 5, 10].find((step) => step * power >= value) ?? 10) * power
}

/**
 * Paid order value per day: one series, so no legend. Columns grow from one baseline with rounded
 * tops; each day's whole column slot is the hover target; only today's column carries a number.
 */
function RevenueChart({ days }: { days: DailyTotal[] }) {
  const [hover, setHover] = useState<number | null>(null)
  const width = 720
  const height = 220
  const left = 64
  const bottom = 28
  const top = 24
  const plotHeight = height - bottom - top
  const slot = (width - left) / days.length
  const barWidth = Math.min(24, slot * 0.6)
  const max = niceCeiling(Math.max(...days.map((d) => d.paidValuePaise)))
  const ticks = [0, max / 2, max]
  const y = (paise: number) => top + plotHeight - (paise / max) * plotHeight
  const shortMoney = (paise: number) =>
    new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', notation: 'compact', maximumFractionDigits: 1 })
      .format(paise / 100)

  const hovered = hover === null ? null : days[hover]
  return (
    <div className="relative">
      <svg viewBox={`0 0 ${width} ${height}`} className="w-full" role="img"
           aria-label={`Paid order value per day for the last ${days.length} days`}>
        {ticks.map((tick) => (
          <g key={tick}>
            <line x1={left} x2={width} y1={y(tick)} y2={y(tick)} stroke={GRID} strokeWidth={1} />
            <text x={left - 8} y={y(tick) + 4} textAnchor="end" className="fill-slate-500 text-[11px]">{shortMoney(tick)}</text>
          </g>
        ))}
        {days.map((day, i) => {
          const x = left + i * slot + (slot - barWidth) / 2
          const barTop = y(day.paidValuePaise)
          const barHeight = top + plotHeight - barTop
          const r = Math.min(4, barHeight)
          const isToday = i === days.length - 1
          return (
            <g key={day.date}>
              {barHeight > 0 && (
                // Rounded data end at the top, square at the baseline.
                <path
                  d={`M${x},${top + plotHeight} V${barTop + r} Q${x},${barTop} ${x + r},${barTop} H${x + barWidth - r} Q${x + barWidth},${barTop} ${x + barWidth},${barTop + r} V${top + plotHeight} Z`}
                  fill={SERIES}
                  opacity={hover === null || hover === i ? 1 : 0.55}
                />
              )}
              {isToday && day.paidValuePaise > 0 && (
                <text x={x + barWidth / 2} y={barTop - 6} textAnchor="middle" className="fill-slate-700 text-[11px] font-medium">
                  {shortMoney(day.paidValuePaise)}
                </text>
              )}
              {(i % 2 === days.length % 2 || isToday) && (
                <text x={left + i * slot + slot / 2} y={height - 8} textAnchor="middle" className="fill-slate-500 text-[11px]">
                  {isToday ? 'Today' : dayLabel(day.date, { day: 'numeric', month: 'short' })}
                </text>
              )}
              <rect
                x={left + i * slot} y={top} width={slot} height={plotHeight} fill="transparent"
                onMouseEnter={() => setHover(i)} onMouseLeave={() => setHover(null)}
                onFocus={() => setHover(i)} onBlur={() => setHover(null)} tabIndex={0}
                aria-label={`${dayLabel(day.date, { day: 'numeric', month: 'long' })}: ${day.paidOrders} paid orders, ${formatPaise(day.paidValuePaise)}`}
              />
            </g>
          )
        })}
        <line x1={left} x2={width} y1={top + plotHeight} y2={top + plotHeight} stroke="#cbd5e1" strokeWidth={1} />
      </svg>
      {hovered && hover !== null && (
        <div
          className="pointer-events-none absolute -translate-x-1/2 rounded-md border border-slate-200 bg-white px-3 py-2 text-xs shadow-md"
          style={{ left: `${((left + hover * slot + slot / 2) / width) * 100}%`, top: 0 }}
        >
          <p className="font-medium">{dayLabel(hovered.date, { weekday: 'short', day: 'numeric', month: 'short' })}</p>
          <p className="tabular-nums text-slate-700">{formatPaise(hovered.paidValuePaise)}</p>
          <p className="text-slate-500">{hovered.paidOrders} paid {hovered.paidOrders === 1 ? 'order' : 'orders'}</p>
        </div>
      )}
    </div>
  )
}

function DailyTable({ days }: { days: DailyTotal[] }) {
  return (
    <table className="w-full text-sm">
      <thead className="text-left text-xs uppercase tracking-wide text-slate-500">
        <tr><th className="py-1">Day</th><th className="py-1 text-right">Paid orders</th><th className="py-1 text-right">Value</th></tr>
      </thead>
      <tbody className="divide-y divide-slate-100 tabular-nums">
        {[...days].reverse().map((day) => (
          <tr key={day.date}>
            <td className="py-1">{dayLabel(day.date, { weekday: 'short', day: 'numeric', month: 'short' })}</td>
            <td className="py-1 text-right">{day.paidOrders}</td>
            <td className="py-1 text-right">{formatPaise(day.paidValuePaise)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

type Attention = { label: string; count: number; to?: string; hint: string }

/** The admin home page: today's trading, the order pipeline, and anything that needs a person. */
export function AdminDashboardPage() {
  const [data, setData] = useState<Dashboard | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [asTable, setAsTable] = useState(false)

  const load = useCallback(() => {
    api<Dashboard>('/api/admin/dashboard')
      .then((d) => {
        setData(d)
        setError(null)
      })
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load the dashboard'))
  }, [])

  useEffect(() => {
    load()
    const timer = window.setInterval(load, 30_000)
    return () => window.clearInterval(timer)
  }, [load])

  if (!data) {
    return (
      <div className="mx-auto mt-8 max-w-5xl">
        <h1 className="text-2xl font-semibold">Dashboard</h1>
        {error ? <p className="mt-4 text-red-600" role="alert">{error}</p> : <p className="mt-4 text-slate-500">Loading…</p>}
      </div>
    )
  }

  const today = data.daily[data.daily.length - 1]
  const week = data.daily.slice(-7)
  const fortnightOrders = sum(data.daily, 'paidOrders')
  const mo = (status: string) => data.merchantOrders[status] ?? 0

  const attention: Attention[] = [
    { label: 'Stores waiting for approval', count: data.stores.PENDING, to: '/admin/merchants', hint: 'Activate or leave pending' },
    { label: 'Refunds needing attention', count: data.refunds.needingAttention, to: '/admin/refunds', hint: 'Failed, escalated or outcome unknown' },
    { label: 'Payments being reconciled', count: data.payments.needingAttention, hint: 'Checked with the provider automatically' },
    { label: 'Events failing to publish', count: data.events.failing, to: '/admin/events', hint: 'Retrying with backoff' },
    { label: 'Dead-lettered messages', count: data.events.deadLetters, to: '/admin/events', hint: 'A consumer gave up on these' },
  ]
  const open = attention.filter((item) => item.count > 0)

  return (
    <div className="mx-auto mt-8 max-w-5xl space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-2">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Dashboard</h1>
          <p className="text-sm text-slate-500">Days are counted in India time. Refreshes every 30 seconds.</p>
        </div>
        {error && <p className="text-sm text-red-600" role="alert">{error}</p>}
      </div>

      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <Tile label="Paid today" value={formatPaise(today.paidValuePaise)} note={`${today.paidOrders} orders`} />
        <Tile label="Last 7 days" value={formatPaise(sum(week, 'paidValuePaise'))} note={`${sum(week, 'paidOrders')} orders`} />
        <Tile
          label="Average order, 14 days"
          value={fortnightOrders ? formatPaise(Math.round(sum(data.daily, 'paidValuePaise') / fortnightOrders)) : '—'}
          note={`${fortnightOrders} paid orders`}
        />
        <Tile label="Refunded so far" value={formatPaise(data.refunds.refundedPaise)}
              note={`${data.refunds.outstanding} still owed`} />
      </div>

      <section className="rounded-xl border border-slate-200 bg-white p-5">
        <div className="mb-3 flex items-center justify-between">
          <h2 className="font-medium">Paid order value, last 14 days</h2>
          <button onClick={() => setAsTable(!asTable)} className="text-sm text-slate-600 underline underline-offset-2">
            {asTable ? 'Show chart' : 'Show as table'}
          </button>
        </div>
        {asTable ? <DailyTable days={data.daily} /> : <RevenueChart days={data.daily} />}
        <p className="mt-2 text-xs text-slate-500">What customers paid, on the day payment was captured, before refunds.</p>
      </section>

      <div className="grid gap-6 lg:grid-cols-2">
        <section className="rounded-xl border border-slate-200 bg-white p-5">
          <h2 className="mb-3 font-medium">Merchant orders</h2>
          <dl className="grid grid-cols-2 gap-x-6 gap-y-2 text-sm">
            {[
              ['Waiting for the merchant', mo('PENDING_DECISION')],
              ['Accepted, not shipped', mo('ACCEPTED')],
              ['Shipped', mo('SHIPPED')],
              ['Delivered', mo('DELIVERED')],
              ['Rejected', mo('REJECTED')],
              ['Cancelled', mo('CANCELLED')],
            ].map(([label, count]) => (
              <div key={label} className="flex justify-between border-b border-slate-100 pb-1">
                <dt className="text-slate-600">{label}</dt>
                <dd className="font-medium tabular-nums">{count}</dd>
              </div>
            ))}
          </dl>
          <p className="mt-3 text-sm text-slate-500">
            {data.stores.ACTIVE} active {data.stores.ACTIVE === 1 ? 'store' : 'stores'}
            {data.stores.SUSPENDED > 0 && `, ${data.stores.SUSPENDED} suspended`}.{' '}
            <Link to="/admin/orders" className="underline underline-offset-2">Accepted orders</Link>
          </p>
        </section>

        <section className="rounded-xl border border-slate-200 bg-white p-5">
          <h2 className="mb-3 font-medium">Needs attention</h2>
          {open.length === 0 ? (
            <p className="rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-900">
              ✓ All clear: no pending stores, stuck refunds, unknown payments or failing events.
            </p>
          ) : (
            <ul className="divide-y divide-slate-100 text-sm">
              {open.map((item) => (
                <li key={item.label} className="flex items-center justify-between gap-3 py-2">
                  <div>
                    <p className="font-medium">
                      <span aria-hidden="true" className="mr-1.5 text-amber-600">!</span>
                      {item.to ? <Link to={item.to} className="underline underline-offset-2">{item.label}</Link> : item.label}
                    </p>
                    <p className="text-xs text-slate-500">{item.hint}</p>
                  </div>
                  <span className="rounded-full bg-amber-50 px-2.5 py-0.5 font-medium tabular-nums text-amber-900">{item.count}</span>
                </li>
              ))}
            </ul>
          )}
          <p className="mt-3 text-xs text-slate-500">{data.events.backlog} events waiting to publish.</p>
        </section>
      </div>
    </div>
  )
}
