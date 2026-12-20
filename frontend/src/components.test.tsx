import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AddUserForm, ConfirmProvider, StatusBar, daysSince, useConfirm } from './components'
import type { StatusInfo } from './types'

const status = (over: Partial<StatusInfo> = {}): StatusInfo => ({
  ok: true,
  schemaVersion: 24,
  dbBytes: 1000,
  ocrAvailable: true,
  lastBackup: { name: 'expenses-20261218-100000-daily.db', kind: 'daily', bytes: 10, modifiedAt: '2026-12-18T10:00:00Z' },
  accounts: [
    { id: 1, name: 'HDFC', kind: 'savings', newestTransaction: '2026-12-10', lastImportAt: null, needsReview: 2 },
    { id: 2, name: 'SBI', kind: 'savings', newestTransaction: '2026-12-15', lastImportAt: null, needsReview: 1 },
  ],
  ...over,
})
const reply = (body: unknown, code = 200) => Promise.resolve(new Response(JSON.stringify(body), { status: code }))

beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn())
})
afterEach(() => {
  vi.unstubAllGlobals()
})

describe('daysSince', () => {
  const now = new Date('2026-12-19T12:00:00Z')
  it('counts whole days', () => {
    expect(daysSince('2026-12-19T01:00:00Z', now)).toBe(0)
    expect(daysSince('2026-12-16T11:00:00Z', now)).toBe(3)
  })
  it('is null for missing or unreadable input and never negative', () => {
    expect(daysSince(null, now)).toBeNull()
    expect(daysSince('not a date', now)).toBeNull()
    expect(daysSince('2027-01-01T00:00:00Z', now)).toBe(0)
  })
})

describe('StatusBar', () => {
  it('shows the newest transaction across accounts, backup age and the review count', async () => {
    vi.mocked(fetch).mockImplementation(() => reply(status()))
    render(<StatusBar now={new Date('2026-12-19T12:00:00Z')} />)
    expect(await screen.findByText(/Newest transaction: 2026-12-15/)).toBeInTheDocument()
    expect(screen.getByText('Last backup: 1 days ago')).toBeInTheDocument()
    expect(screen.getByText(/3 to review/)).toBeInTheDocument()
  })
  it('warns when there is no backup, or an old one', async () => {
    vi.mocked(fetch).mockImplementation(() => reply(status({ lastBackup: undefined })))
    const { unmount } = render(<StatusBar />)
    expect(await screen.findByText('No backup yet')).toHaveClass('warn')
    unmount()
    vi.mocked(fetch).mockImplementation(() => reply(status()))
    render(<StatusBar now={new Date('2026-12-30T00:00:00Z')} />)
    expect(await screen.findByText(/Last backup: 11 days ago/)).toHaveClass('warn')
  })
  it('tells you when Tesseract is missing', async () => {
    vi.mocked(fetch).mockImplementation(() => reply(status({ ocrAvailable: false })))
    render(<StatusBar now={new Date('2026-12-19T12:00:00Z')} />)
    expect(await screen.findByText(/Tesseract not found/)).toHaveClass('warn')
  })
  it('stays out of the way when the status cannot be loaded', async () => {
    vi.mocked(fetch).mockImplementation(() => reply({ error: 'boom' }, 500))
    const { container } = render(<StatusBar />)
    await waitFor(() => expect(fetch).toHaveBeenCalled())
    expect(container).toBeEmptyDOMElement()
  })
})

describe('AddUserForm', () => {
  it('creates the user with both names and reports the new id', async () => {
    vi.mocked(fetch).mockImplementation(() => reply({ id: 7 }))
    const created = vi.fn()
    render(<AddUserForm onCreated={created} onError={vi.fn()} onCancel={vi.fn()} />)
    expect(screen.getByRole('button', { name: 'Add' })).toBeDisabled()
    await userEvent.type(screen.getByLabelText(/^Name\b/), ' Asha ')
    await userEvent.type(screen.getByLabelText(/Names on statements/), 'ASHA K')
    await userEvent.click(screen.getByRole('button', { name: 'Add' }))
    await waitFor(() => expect(created).toHaveBeenCalledWith(7))
    const [url, init] = vi.mocked(fetch).mock.calls[0]
    expect(url).toBe('/api/users')
    expect(JSON.parse(String(init?.body))).toEqual({ name: 'Asha', ownNames: 'ASHA K' })
  })
  it('shows the server message and lets the person try again', async () => {
    vi.mocked(fetch).mockImplementation(() => reply({ error: 'Name already used' }, 400))
    const failed = vi.fn()
    render(<AddUserForm onCreated={vi.fn()} onError={failed} onCancel={vi.fn()} />)
    await userEvent.type(screen.getByLabelText(/^Name\b/), 'Asha')
    await userEvent.click(screen.getByRole('button', { name: 'Add' }))
    await waitFor(() => expect(failed).toHaveBeenCalledWith('Name already used'))
    expect(screen.getByRole('button', { name: 'Add' })).toBeEnabled()
  })
  it('cancel closes without calling the server', async () => {
    const cancel = vi.fn()
    render(<AddUserForm onCreated={vi.fn()} onError={vi.fn()} onCancel={cancel} />)
    await userEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(cancel).toHaveBeenCalled()
    expect(fetch).not.toHaveBeenCalled()
  })
})

describe('confirm dialog', () => {
  function Asker({ onResult }: { onResult: (ok: boolean) => void }) {
    const confirm = useConfirm()
    return <button onClick={async () => onResult(await confirm('Delete everything?', 'Delete'))}>ask</button>
  }
  const setup = () => {
    const onResult = vi.fn()
    render(
      <ConfirmProvider>
        <Asker onResult={onResult} />
      </ConfirmProvider>,
    )
    return { onResult, user: userEvent.setup() }
  }

  it('shows an alertdialog with the question, focuses Cancel, and resolves false on Cancel', async () => {
    const { onResult, user } = setup()
    await user.click(screen.getByText('ask'))
    const dialog = await screen.findByRole('alertdialog')
    expect(dialog).toHaveTextContent('Delete everything?')
    expect(screen.getByRole('button', { name: 'Cancel' })).toHaveFocus()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(onResult).toHaveBeenCalledWith(false))
    expect(screen.queryByRole('alertdialog')).toBeNull()
  })

  it('resolves true on the confirm button, using its label', async () => {
    const { onResult, user } = setup()
    await user.click(screen.getByText('ask'))
    await user.click(await screen.findByRole('button', { name: 'Delete' }))
    await waitFor(() => expect(onResult).toHaveBeenCalledWith(true))
  })

  it('Escape cancels, Tab stays inside the dialog, and focus returns to the opener', async () => {
    const { onResult, user } = setup()
    const opener = screen.getByText('ask')
    await user.click(opener)
    await screen.findByRole('alertdialog')
    await user.tab()
    expect(screen.getByRole('button', { name: 'Delete' })).toHaveFocus()
    await user.tab()
    expect(screen.getByRole('button', { name: 'Cancel' })).toHaveFocus()
    await user.keyboard('{Escape}')
    await waitFor(() => expect(onResult).toHaveBeenCalledWith(false))
    expect(opener).toHaveFocus()
  })

  it('without a provider it falls back to the browser confirm', async () => {
    const spy = vi.spyOn(window, 'confirm').mockReturnValue(true)
    const onResult = vi.fn()
    render(<Asker onResult={onResult} />)
    await userEvent.click(screen.getByText('ask'))
    await waitFor(() => expect(onResult).toHaveBeenCalledWith(true))
    expect(spy).toHaveBeenCalledWith('Delete everything?')
    spy.mockRestore()
  })
})
