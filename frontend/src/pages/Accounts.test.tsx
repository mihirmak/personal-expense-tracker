import { render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import Accounts from './Accounts'

const respond = (body: unknown) =>
  vi.stubGlobal(
    'fetch',
    vi.fn(() => Promise.resolve(new Response(JSON.stringify(body), { status: 200 }))),
  )

beforeEach(() => localStorage.clear())
afterEach(() => vi.unstubAllGlobals())

it('shows the getting-started steps when there are no accounts', async () => {
  respond([])
  render(
    <MemoryRouter>
      <Accounts />
    </MemoryRouter>,
  )
  expect(await screen.findByRole('region', { name: 'Getting started' })).toBeInTheDocument()
})

it('hides them once an account exists', async () => {
  respond([{ id: 1, displayName: 'HDFC Savings', kind: 'savings', last4: '1234', balancePaise: 100, lastStatementTo: null }])
  render(
    <MemoryRouter>
      <Accounts />
    </MemoryRouter>,
  )
  await waitFor(() => expect(screen.getByText('HDFC Savings')).toBeInTheDocument())
  expect(screen.queryByRole('region', { name: 'Getting started' })).toBeNull()
})
