import { useCallback, useEffect, useRef, useState } from 'react'

/** Selected user, remembered across reloads; sent on every call so the backend scopes all data to them. */
export const getUserId = () => localStorage.getItem('userId') ?? '1'
export const setUserId = (id: string | number) => localStorage.setItem('userId', String(id))

/** A failed call: the message is what the server said (or a fallback), `status` is the HTTP status (0 = could not reach the server). */
export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message)
  }
}

export async function api<T = unknown>(path: string, init?: RequestInit): Promise<T> {
  let res: Response
  try {
    res = await fetch('/api' + path, { ...init, headers: { ...(init?.headers as Record<string, string>), 'X-User-Id': getUserId() } })
  } catch {
    throw new ApiError('Could not reach the server. Is the backend running?', 0)
  }
  const body = await res.json().catch(() => ({}))
  if (!res.ok) throw new ApiError(body.error || `Request failed (${res.status})`, res.status)
  return body as T
}

/** A readable message from anything that was thrown. */
export const errMsg = (e: unknown): string => (e instanceof Error ? e.message : String(e))

export const json = (method: string, body: unknown): RequestInit => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body),
})

/**
 * Fetch on mount and whenever `path` changes; `reload()` refetches.
 * Only the newest request may write the result: a slow response for an earlier path (or after unmount) is dropped,
 * so quick filter changes can never show the data of the previous filter.
 */
export function useApi<T>(path: string) {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const latest = useRef(0)
  const reload = useCallback(() => {
    const mine = ++latest.current
    setLoading(true)
    api<T>(path)
      .then((d) => {
        if (mine === latest.current) {
          setData(d)
          setError(null)
        }
      })
      .catch((e: unknown) => {
        if (mine === latest.current) setError(errMsg(e))
      })
      .finally(() => {
        if (mine === latest.current) setLoading(false)
      })
  }, [path])
  useEffect(() => {
    reload()
    // `latest` is a request counter, not a DOM ref: bumping the current value on cleanup is the point
    // unmount or path change: whatever is still in flight is stale
    return () => {
      // eslint-disable-next-line react-hooks/exhaustive-deps
      latest.current++
    }
  }, [reload])
  return { data, error, loading, reload }
}

/** Paise (integer) -> "₹1,23,456.78" (Indian grouping). */
export function inr(paise: number | null | undefined): string {
  if (paise === null || paise === undefined) return '—'
  const neg = paise < 0
  const abs = Math.abs(paise)
  const rupees = Math.floor(abs / 100)
  const p = String(abs % 100).padStart(2, '0')
  const s = String(rupees)
  const last3 = s.slice(-3)
  const rest = s.slice(0, -3).replace(/\B(?=(\d{2})+(?!\d))/g, ',')
  return (neg ? '-' : '') + '₹' + (rest ? rest + ',' : '') + last3 + '.' + p
}

export const TXN_TYPES = ['expense', 'income', 'refund', 'self_transfer', 'cc_payment', 'investment', 'investment_redemption', 'fee', 'interest']

export const uuid = () => crypto.randomUUID()
