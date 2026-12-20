import { createContext, useCallback, useContext, useEffect, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'
import { api, json, useApi } from './api'
import type { StatusInfo } from './types'

/** Whole days between an ISO timestamp / date and `now` (never negative). */
export function daysSince(iso: string | null | undefined, now: Date = new Date()): number | null {
  if (!iso) return null
  const t = Date.parse(iso.length === 10 ? iso + 'T00:00:00' : iso)
  if (Number.isNaN(t)) return null
  return Math.max(0, Math.floor((now.getTime() - t) / 86_400_000))
}

/** Download everything the current user owns as one JSON file (GET /api/export). */
async function exportAll() {
  const data = await api<unknown>('/export')
  const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }))
  const a = document.createElement('a')
  a.href = url
  a.download = `expense-tracker-export-${new Date().toISOString().slice(0, 10)}.json`
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

/** One line that answers "can I trust what I'm looking at?": how fresh the newest data is and when the last backup was made. */
export function StatusBar({ now }: { now?: Date }) {
  const s = useApi<StatusInfo>('/status')
  if (!s.data) return null
  const newest =
    s.data.accounts
      .map((a) => a.newestTransaction)
      .filter((d): d is string => !!d)
      .sort()
      .pop() ?? null
  const backupAge = daysSince(s.data.lastBackup?.modifiedAt, now)
  const review = s.data.accounts.reduce((n, a) => n + a.needsReview, 0)
  return (
    <div className="muted status-bar" role="status">
      {newest ? `Newest transaction: ${newest}` : 'No transactions yet'}
      {' · '}
      {s.data.lastBackup ? (
        <span className={backupAge !== null && backupAge > 3 ? 'warn' : undefined}>Last backup: {backupAge === 0 ? 'today' : `${backupAge} days ago`}</span>
      ) : (
        <span className="warn">No backup yet</span>
      )}
      {review > 0 && <> · {review} to review</>}
      {s.data.ocrAvailable === false && (
        <>
          {' · '}
          <span className="warn">Tesseract not found: ICICI card PDFs need it (brew install tesseract)</span>
        </>
      )}
      {' · '}
      <button type="button" className="link" onClick={exportAll}>
        Export all data (JSON)
      </button>
      {!s.data.ok && (
        <>
          {' '}
          · <span className="warn">database check failed</span>
        </>
      )}
    </div>
  )
}

/** Inline replacement for the two browser prompts: name plus the names banks print for that person. */
export function AddUserForm({ onCreated, onError, onCancel }: { onCreated: (id: number) => void; onError: (m: string) => void; onCancel: () => void }) {
  const [name, setName] = useState('')
  const [ownNames, setOwnNames] = useState('')
  const [busy, setBusy] = useState(false)
  const submit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (!name.trim() || busy) return
    setBusy(true)
    try {
      const u = await api<{ id: number }>('/users', json('POST', { name: name.trim(), ownNames: ownNames.trim() }))
      onCreated(u.id)
    } catch (err) {
      onError(err instanceof Error ? err.message : String(err))
      setBusy(false)
    }
  }
  return (
    <form className="add-user" onSubmit={submit} aria-label="Add user">
      <label>
        Name <input value={name} onChange={(e) => setName(e.target.value)} autoFocus required />
      </label>
      <label title="The truncated name your bank prints for this person, e.g. RAHUL SH. Used to spot transfers between own accounts.">
        Names on statements <input value={ownNames} onChange={(e) => setOwnNames(e.target.value)} placeholder="comma separated, optional" />
      </label>
      <button type="submit" disabled={!name.trim() || busy}>
        Add
      </button>
      <button type="button" className="secondary" onClick={onCancel}>
        Cancel
      </button>
    </form>
  )
}

// ---- Confirmation dialog -------------------------------------------------------------------------------------------

/** Asks the person a yes/no question; resolves true on "Continue", false on "Cancel" or Escape. */
export type ConfirmFn = (message: string, confirmLabel?: string) => Promise<boolean>

// Without a provider (a page rendered on its own) fall back to the browser's own dialog, so nothing silently auto-confirms.
const ConfirmContext = createContext<ConfirmFn>((message) => Promise.resolve(window.confirm(message)))

/** Use instead of `window.confirm`: an accessible, keyboard-operable modal that works the same in every browser. */
export const useConfirm = (): ConfirmFn => useContext(ConfirmContext)

interface Pending {
  message: string
  confirmLabel: string
  resolve: (ok: boolean) => void
}

export function ConfirmProvider({ children }: { children: ReactNode }) {
  const [pending, setPending] = useState<Pending | null>(null)
  const confirm = useCallback<ConfirmFn>(
    (message, confirmLabel = 'Continue') => new Promise<boolean>((resolve) => setPending({ message, confirmLabel, resolve })),
    [],
  )
  const answer = (ok: boolean) => {
    pending?.resolve(ok)
    setPending(null)
  }
  return (
    <ConfirmContext.Provider value={confirm}>
      {children}
      {pending && <ConfirmDialog message={pending.message} confirmLabel={pending.confirmLabel} onAnswer={answer} />}
    </ConfirmContext.Provider>
  )
}

function ConfirmDialog({ message, confirmLabel, onAnswer }: { message: string; confirmLabel: string; onAnswer: (ok: boolean) => void }) {
  const cancelRef = useRef<HTMLButtonElement>(null)
  const okRef = useRef<HTMLButtonElement>(null)
  useEffect(() => {
    const before = document.activeElement as HTMLElement | null
    cancelRef.current?.focus() // the safe choice has focus, so Enter never confirms by accident
    return () => before?.focus?.()
  }, [])
  const onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'Escape') {
      e.stopPropagation()
      onAnswer(false)
    } else if (e.key === 'Tab') {
      // keep focus inside the dialog: two buttons, so Tab simply alternates
      e.preventDefault()
      ;(document.activeElement === cancelRef.current ? okRef : cancelRef).current?.focus()
    }
  }
  return (
    <div className="confirm-backdrop" onKeyDown={onKeyDown}>
      <div className="confirm-dialog" role="alertdialog" aria-modal="true" aria-labelledby="confirm-text">
        <p id="confirm-text">{message}</p>
        <div className="confirm-actions">
          <button ref={cancelRef} className="secondary" onClick={() => onAnswer(false)}>
            Cancel
          </button>
          <button ref={okRef} onClick={() => onAnswer(true)}>
            {confirmLabel}
          </button>
        </div>
      </div>
    </div>
  )
}
