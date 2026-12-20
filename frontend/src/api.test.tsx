import { act, renderHook, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, api, getUserId, inr, setUserId, useApi } from './api'

function reply(body: unknown, status = 200) {
  return Promise.resolve(new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }))
}

describe('inr', () => {
  it('uses Indian digit grouping and two decimals', () => {
    expect(inr(0)).toBe('₹0.00')
    expect(inr(5)).toBe('₹0.05')
    expect(inr(123456)).toBe('₹1,234.56')
    expect(inr(12345678900)).toBe('₹12,34,56,789.00')
  })
  it('keeps the sign in front of the symbol', () => {
    expect(inr(-250000)).toBe('-₹2,500.00')
  })
  it('shows a dash when there is no value', () => {
    expect(inr(null)).toBe('—')
    expect(inr(undefined)).toBe('—')
  })
})

describe('api', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn())
  })
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('sends the selected user on every call', async () => {
    setUserId(7)
    vi.mocked(fetch).mockImplementation(() => reply({ ok: true }))
    await api('/accounts')
    const [url, init] = vi.mocked(fetch).mock.calls[0]
    expect(url).toBe('/api/accounts')
    expect((init?.headers as Record<string, string>)['X-User-Id']).toBe('7')
  })

  it('defaults to user 1', () => {
    expect(getUserId()).toBe('1')
  })

  it('turns an error body into an ApiError with the status', async () => {
    vi.mocked(fetch).mockImplementation(() => reply({ error: 'Import not found' }, 404))
    await expect(api('/imports/9')).rejects.toMatchObject({ message: 'Import not found', status: 404 })
  })

  it('falls back to a generic message when the body is not JSON', async () => {
    vi.mocked(fetch).mockImplementation(() => Promise.resolve(new Response('<html>oops</html>', { status: 502 })))
    await expect(api('/x')).rejects.toThrow('Request failed (502)')
  })

  it('says so when the backend cannot be reached', async () => {
    vi.mocked(fetch).mockImplementation(() => Promise.reject(new TypeError('Failed to fetch')))
    const err = (await api('/x').catch((e: unknown) => e)) as ApiError
    expect(err).toBeInstanceOf(ApiError)
    expect(err.status).toBe(0)
    expect(err.message).toMatch(/backend running/)
  })
})

describe('useApi', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn())
  })
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('loads, then exposes data and loading=false', async () => {
    vi.mocked(fetch).mockImplementation(() => reply([{ id: 1 }]))
    const { result } = renderHook(() => useApi<{ id: number }[]>('/accounts'))
    expect(result.current.loading).toBe(true)
    await waitFor(() => expect(result.current.loading).toBe(false))
    expect(result.current.data).toEqual([{ id: 1 }])
    expect(result.current.error).toBeNull()
  })

  it('reports an error message', async () => {
    vi.mocked(fetch).mockImplementation(() => reply({ error: 'Unknown user 9' }, 400))
    const { result } = renderHook(() => useApi('/accounts'))
    await waitFor(() => expect(result.current.error).toBe('Unknown user 9'))
  })

  it('ignores a slow answer for an earlier path (no flash of the previous filter)', async () => {
    let finishSlow: (r: Response) => void = () => {}
    vi.mocked(fetch).mockImplementation((url) =>
      String(url).endsWith('slow')
        ? new Promise<Response>((resolve) => {
            finishSlow = resolve
          })
        : reply({ which: 'fast' }),
    )
    const { result, rerender } = renderHook(({ p }) => useApi<{ which: string }>(p), { initialProps: { p: '/slow' } })
    rerender({ p: '/fast' })
    await waitFor(() => expect(result.current.data).toEqual({ which: 'fast' }))
    await act(async () => {
      finishSlow(new Response(JSON.stringify({ which: 'slow' }), { status: 200 }))
      await Promise.resolve()
    })
    expect(result.current.data).toEqual({ which: 'fast' })
  })

  it('reload fetches again', async () => {
    let n = 0
    vi.mocked(fetch).mockImplementation(() => reply({ n: ++n }))
    const { result } = renderHook(() => useApi<{ n: number }>('/x'))
    await waitFor(() => expect(result.current.data).toEqual({ n: 1 }))
    act(() => result.current.reload())
    await waitFor(() => expect(result.current.data).toEqual({ n: 2 }))
  })
})
