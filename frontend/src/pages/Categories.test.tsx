import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import Categories from './Categories'

const cats = [
  { id: 1, name: 'Food', kind: 'expense', mine: false },
  { id: 30, name: 'Pets', kind: 'expense', mine: true },
]
let calls: { url: string; method: string; body?: string }[] = []
beforeEach(() => {
  localStorage.clear()
  calls = []
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string, init?: RequestInit) => {
      calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string | undefined })
      return Promise.resolve(new Response(JSON.stringify(url.endsWith('/categories') && !init?.method ? cats : { id: 31 }), { status: 200 }))
    }),
  )
})
afterEach(() => vi.unstubAllGlobals())

it('lets you change only your own categories', async () => {
  render(<Categories />)
  await waitFor(() => expect(screen.getByText('Pets')).toBeInTheDocument())
  expect(screen.getAllByRole('button', { name: 'Rename' })).toHaveLength(1)
  expect(screen.getAllByText('Shared')).toHaveLength(1)
})

it('adds a category', async () => {
  render(<Categories />)
  await screen.findByText('Pets')
  await userEvent.type(screen.getByLabelText('New category'), 'Gifts')
  await userEvent.click(screen.getByRole('button', { name: 'Add' }))
  await waitFor(() => expect(calls.some((c) => c.method === 'POST' && c.body?.includes('Gifts'))).toBe(true))
})
