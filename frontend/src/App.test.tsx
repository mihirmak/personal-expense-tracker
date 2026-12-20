import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import App from './App'

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      const body = url.endsWith('/users')
        ? [{ id: 1, name: 'Asha' }]
        : url.endsWith('/status')
          ? { ok: true, schemaVersion: 24, dbBytes: 1, lastBackup: null, accounts: [] }
          : []
      return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }))
    }),
  )
})
afterEach(() => {
  vi.unstubAllGlobals()
})

it('routes between pages, lists users and shows the status line', async () => {
  render(
    <MemoryRouter initialEntries={['/']}>
      <App />
    </MemoryRouter>,
  )
  expect(await screen.findByRole('option', { name: 'Asha' })).toBeInTheDocument()
  expect(await screen.findByText('No backup yet')).toBeInTheDocument()
  // "/" redirects to Accounts, whose nav link is the active one
  expect(screen.getByRole('link', { name: 'Accounts' })).toHaveAttribute('aria-current', 'page')
  await userEvent.click(screen.getByRole('link', { name: 'Import' }))
  expect(screen.getByRole('link', { name: 'Import' })).toHaveAttribute('aria-current', 'page')
  expect(screen.getByRole('link', { name: 'Accounts' })).not.toHaveAttribute('aria-current')
})

it('opens the add-user form instead of a browser prompt', async () => {
  const prompt = vi.spyOn(window, 'prompt')
  render(
    <MemoryRouter>
      <App />
    </MemoryRouter>,
  )
  await userEvent.click(screen.getByRole('button', { name: '+ User' }))
  expect(screen.getByRole('form', { name: 'Add user' })).toBeInTheDocument()
  expect(prompt).not.toHaveBeenCalled()
})
