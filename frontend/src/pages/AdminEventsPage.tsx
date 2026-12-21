import { useCallback, useEffect, useState } from 'react'
import { api, ApiError } from '../api/client'

type Summary = {
  backlog: number
  oldestUnpublishedAt: string | null
  deadLetters: number
  failing: { id: string; topic: string; eventType: string; attempts: number; lastError: string; nextAttemptAt: string }[]
  recentDeadLetters: { id: string; topic: string; key: string | null; payload: string | null; error: string | null; receivedAt: string }[]
}

/** Health of the event pipeline: the outbox backlog, events failing to publish, and dead letters. Read-only. */
export function AdminEventsPage() {
  const [summary, setSummary] = useState<Summary | null>(null)
  const [error, setError] = useState<string | null>(null)

  const load = useCallback(() => {
    api<Summary>('/api/admin/events')
      .then(setSummary)
      .catch((err: unknown) => setError(err instanceof ApiError ? err.message : 'Could not load event status'))
  }, [])

  useEffect(() => {
    load()
    const timer = window.setInterval(load, 5000)
    return () => window.clearInterval(timer)
  }, [load])

  return (
    <div className="mx-auto mt-8 max-w-4xl space-y-4">
      <h1 className="text-2xl font-semibold">Events</h1>
      {error && <p className="text-red-600" role="alert">{error}</p>}
      {summary && (
        <>
          <div className="grid grid-cols-3 gap-3">
            <Stat label="Waiting to publish" value={summary.backlog} warn={summary.backlog > 100} />
            <Stat
              label="Oldest waiting"
              value={summary.oldestUnpublishedAt ? new Date(summary.oldestUnpublishedAt).toLocaleTimeString('en-IN') : '—'}
              warn={false}
            />
            <Stat label="Dead letters" value={summary.deadLetters} warn={summary.deadLetters > 0} />
          </div>
          <section className="rounded-lg border border-slate-200 bg-white">
            <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-medium">Failing to publish</h2>
            <ul className="divide-y divide-slate-200 text-sm">
              {summary.failing.map((e) => (
                <li key={e.id} className="px-4 py-2">
                  <p>{e.eventType} → {e.topic} · {e.attempts} attempt(s), next {new Date(e.nextAttemptAt).toLocaleTimeString('en-IN')}</p>
                  <p className="text-xs text-red-700">{e.lastError}</p>
                </li>
              ))}
              {summary.failing.length === 0 && <li className="px-4 py-3 text-slate-500">None.</li>}
            </ul>
          </section>
          <section className="rounded-lg border border-slate-200 bg-white">
            <h2 className="border-b border-slate-200 px-4 py-2 text-sm font-medium">Recent dead letters</h2>
            <ul className="divide-y divide-slate-200 text-sm">
              {summary.recentDeadLetters.map((d) => (
                <li key={d.id} className="px-4 py-2">
                  <p>{d.topic} · {new Date(d.receivedAt).toLocaleString('en-IN')}</p>
                  <p className="truncate font-mono text-xs text-slate-600">{d.payload}</p>
                  <p className="text-xs text-red-700">{d.error}</p>
                </li>
              ))}
              {summary.recentDeadLetters.length === 0 && <li className="px-4 py-3 text-slate-500">None.</li>}
            </ul>
          </section>
        </>
      )}
    </div>
  )
}

function Stat({ label, value, warn }: { label: string; value: number | string; warn: boolean }) {
  return (
    <div className={`rounded-lg border p-4 ${warn ? 'border-red-200 bg-red-50' : 'border-slate-200 bg-white'}`}>
      <p className="text-xs text-slate-500">{label}</p>
      <p className="text-2xl font-semibold">{value}</p>
    </div>
  )
}
