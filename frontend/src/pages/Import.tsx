import { useEffect, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { api, inr, json, TXN_TYPES, useApi, errMsg } from '../api'
import { useConfirm } from '../components'
import type { Account, Category, ImportCheck, ImportHistoryRow, ImportPreview, PpfPreviewData, PreviewRow, RollbackImpact } from '../types'
import { CardReview } from './Cards'

type ItemState = 'queued' | 'uploading' | 'ready' | 'failed' | 'committing' | 'committed'
type Item = { key: string; file: File; state: ItemState; p?: ImportPreview; error?: string }
const fileKey = (f: File) => `${f.name}|${f.size}|${f.lastModified}`
const checksOk = (p: ImportPreview) => !!p.checks?.every((c: ImportCheck) => c.ok)
const freshRows = (p: ImportPreview) => p.rows.filter((r) => !r.duplicate).length
const canCommit = (p: ImportPreview) => p.status === 'previewed' && checksOk(p) && freshRows(p) > 0
const commitPath = (p: ImportPreview) => `/${p.kind === 'ppf' ? 'ppf-imports' : 'imports'}/${p.id}/commit`
const STATE_LABEL: Record<ItemState, string> = {
  queued: 'Queued',
  uploading: 'Parsing…',
  ready: 'Ready to commit',
  failed: 'Failed',
  committing: 'Committing…',
  committed: 'Committed',
}

export default function Import() {
  const confirm = useConfirm()
  const accounts = useApi<Account[]>('/accounts')
  const cats = useApi<Category[]>('/categories')
  const history = useApi<ImportHistoryRow[]>('/imports')
  const [items, setItems] = useState<Item[]>([])
  const [password, setPassword] = useState('')
  const [sp] = useSearchParams()
  const [accountId, setAccountId] = useState(sp.get('accountId') ?? '')
  const [drag, setDrag] = useState(false)
  const [preview, setPreview] = useState<ImportPreview | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  const patch = (key: string, p: Partial<Item>) => setItems((cur) => cur.map((i) => (i.key === key ? { ...i, ...p } : i)))
  const addFiles = (list: FileList | File[] | null) => {
    const files = Array.from(list ?? [])
    if (!files.length) return
    setItems((cur) => {
      const seen = new Set(cur.map((i) => i.key))
      const add = files.filter((f) => !seen.has(fileKey(f)) && seen.add(fileKey(f))).map((f): Item => ({ key: fileKey(f), file: f, state: 'queued' }))
      return [...cur, ...add]
    })
  }
  // keep the open preview and its queue row in step (row edits, commit)
  useEffect(() => {
    if (!preview) return
    setItems((cur) =>
      cur.map((i) =>
        i.p && i.p.kind === preview.kind && i.p.id === preview.id ? { ...i, p: preview, state: preview.status === 'committed' ? 'committed' : i.state } : i,
      ),
    )
  }, [preview])

  // one request per file, one after another: each file gets its own import record (the same log entry as a single upload)
  const upload = async () => {
    const todo = items.filter((i) => i.state === 'queued' || i.state === 'failed')
    if (!todo.length) return
    setBusy(true)
    setErr(null)
    for (const it of todo) {
      patch(it.key, { state: 'uploading', error: undefined })
      const fd = new FormData()
      fd.append('file', it.file)
      if (password) fd.append('password', password)
      if (accountId) fd.append('accountId', accountId)
      try {
        const p = await api<ImportPreview>('/imports', { method: 'POST', body: fd })
        patch(it.key, { p, state: p.status === 'committed' ? 'committed' : 'ready' })
        if (items.length === 1) setPreview(p)
      } catch (e) {
        patch(it.key, { state: 'failed', error: errMsg(e) })
        if (items.length === 1) setErr(errMsg(e))
      }
    }
    history.reload()
    setBusy(false)
  }
  const ready = items.filter((i): i is Item & { p: ImportPreview } => i.state === 'ready' && !!i.p && canCommit(i.p))
  const commitAll = async () => {
    // oldest period first, so later statements see the earlier ones
    const todo = [...ready].sort((a, b) => (a.p.periodFrom ?? '').localeCompare(b.p.periodFrom ?? '') || a.p.id - b.p.id)
    if (!todo.length) return
    setBusy(true)
    setErr(null)
    for (const it of todo) {
      patch(it.key, { state: 'committing', error: undefined })
      try {
        const p = await api<ImportPreview>(commitPath(it.p), { method: 'POST' })
        patch(it.key, { p, state: 'committed' })
        setPreview((cur) => (cur && cur.kind === p.kind && cur.id === p.id ? p : cur))
      } catch (e) {
        patch(it.key, { state: 'ready', error: errMsg(e) })
      }
    }
    history.reload()
    accounts.reload()
    setBusy(false)
  }
  const openItem = (i: Item) => i.p && setPreview(i.p)
  const removeItem = (key: string) => setItems((cur) => cur.filter((i) => i.key !== key))
  const pending = items.filter((i) => i.state === 'queued' || i.state === 'failed').length

  const edit = async (i: number, patch: Record<string, unknown>) => {
    try {
      if (preview?.kind !== 'bank') return
      const row = await api<PreviewRow>(`/imports/${preview.id}/rows/${i}`, json('PATCH', patch))
      setPreview({ ...preview, rows: preview.rows.map((r, k) => (k === i ? row : r)) })
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const commit = async () => {
    if (!preview) return
    setBusy(true)
    setErr(null)
    try {
      setPreview(await api<ImportPreview>(`/${preview.kind === 'ppf' ? 'ppf-imports' : 'imports'}/${preview.id}/commit`, { method: 'POST' }))
      history.reload()
      accounts.reload()
    } catch (e) {
      setErr(errMsg(e))
    }
    setBusy(false)
  }
  /** Undo a committed bank/card import (not PPF): shows what will go, asks, then removes it so the file can be imported again. */
  const rollback = async () => {
    if (!preview) return
    setBusy(true)
    setErr(null)
    try {
      const impact = await api<RollbackImpact>(`/imports/${preview.id}/rollback-impact`)
      const edited = impact.editedRows ? `\n${impact.editedRows} of them have changes you made by hand; those changes will be lost.` : ''
      if (
        await confirm(
          `Undo "${impact.fileName}"?\n\nThis removes its ${impact.rows} transactions and their links.${edited}\nYou can import the file again afterwards.`,
          'Undo import',
        )
      ) {
        await api(`/imports/${preview.id}/rollback`, { method: 'POST' })
        setPreview(null)
        history.reload()
        accounts.reload()
      }
    } catch (e) {
      setErr(errMsg(e))
    }
    setBusy(false)
  }
  const open = async (h: ImportHistoryRow) => {
    try {
      setPreview(await api<ImportPreview>((h.kind === 'ppf' ? '/ppf-imports/' : '/imports/') + h.id))
    } catch (e) {
      setErr(errMsg(e))
    }
  }

  const allOk = preview?.checks?.every((c) => c.ok)
  const committed = preview?.status === 'committed'
  const newRows = preview?.rows?.filter((r) => !r.duplicate).length ?? 0

  return (
    <>
      <h1>Import statements</h1>
      {err && <div className="error">{err}</div>}
      <div className="card">
        <div className="row">
          <div
            onDragOver={(e) => {
              e.preventDefault()
              setDrag(true)
            }}
            onDragLeave={() => setDrag(false)}
            onDrop={(e) => {
              e.preventDefault()
              setDrag(false)
              addFiles(e.dataTransfer.files)
            }}
            style={{
              border: '2px dashed ' + (drag ? '#1a47b8' : '#c9ced6'),
              borderRadius: 8,
              padding: '14px 20px',
              minWidth: 280,
              textAlign: 'center',
              background: drag ? '#e8eefc' : '#fafbfc',
            }}
          >
            {items.length ? (
              <b>
                {items.length} file{items.length > 1 ? 's' : ''} selected
              </b>
            ) : (
              'Drop one or more HDFC (.xls or .pdf), HDFC credit-card (.xls), Scapia credit-card (.pdf), ICICI credit-card (.pdf), SBI (.xlsx) or SBI PPF (.xlsx) statements here'
            )}
            <div>
              <label style={{ display: 'inline' }}>
                <input
                  type="file"
                  aria-label="Statement files"
                  multiple
                  accept=".xls,.xlsx,.pdf"
                  onChange={(e) => {
                    addFiles(e.target.files)
                    e.target.value = ''
                  }}
                />
              </label>
            </div>
          </div>
          <label>
            Account
            <select value={accountId} onChange={(e) => setAccountId(e.target.value)}>
              <option value="">Auto-detect</option>
              {accounts.data
                ?.filter((a) => a.kind !== 'cash')
                .map((a) => (
                  <option key={a.id} value={a.id}>
                    {a.displayName}
                  </option>
                ))}
            </select>
          </label>
          <label>
            Password (if locked, used for every file)
            <input type="password" value={password} onChange={(e) => setPassword(e.target.value)} />
          </label>
          <button disabled={!pending || busy} onClick={upload}>
            {pending > 1 ? `Upload & preview ${pending} files` : 'Upload & preview'}
          </button>
        </div>
        <div className="muted">Files are parsed in memory and never stored; only a hash and the parsed rows are kept.</div>
      </div>

      {items.length > 1 && (
        <div className="card">
          <div className="row" style={{ marginBottom: 8 }}>
            <b>{items.length} files</b>
            <span className="muted">
              {items.filter((i) => i.state === 'committed').length} committed · {ready.length} ready to commit ·{' '}
              {items.filter((i) => i.state === 'failed').length} failed
            </span>
            <button disabled={busy || !ready.length} onClick={commitAll}>
              Commit {ready.length} ready file{ready.length === 1 ? '' : 's'}
            </button>
            <button className="secondary" disabled={busy} onClick={() => setItems([])}>
              Clear list
            </button>
          </div>
          <table>
            <thead>
              <tr>
                <th>File</th>
                <th>Account</th>
                <th>Period</th>
                <th className="num">New</th>
                <th className="num">Duplicates</th>
                <th className="num">Review</th>
                <th>Status</th>
                <th>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {items.map((i) => {
                const p = i.p
                const fresh = p ? freshRows(p) : 0
                return (
                  <tr key={i.key}>
                    <td>{i.file.name}</td>
                    <td>
                      {p ? (
                        p.kind === 'ppf' ? (
                          <>
                            SBI PPF ••{p.accountLast4} <span className="badge inv">PPF</span>
                          </>
                        ) : (
                          p.account
                        )
                      ) : (
                        ''
                      )}
                    </td>
                    <td>{p ? `${p.periodFrom} → ${p.periodTo}` : ''}</td>
                    <td className="num">{p ? (p.status === 'committed' ? p.rowsInserted : fresh) : ''}</td>
                    <td className="num">{p ? (p.status === 'committed' ? p.rowsDuplicate : p.rows.length - fresh) : ''}</td>
                    <td className="num">{p && p.kind !== 'ppf' ? p.rows.filter((r) => r.needsReview && !r.duplicate).length : ''}</td>
                    <td>
                      <span className={i.state === 'failed' ? 'bad' : i.state === 'committed' ? 'ok' : ''}>{STATE_LABEL[i.state]}</span>
                      {p && i.state === 'ready' && !checksOk(p) && <span className="badge review">checks failed</span>}
                      {p && i.state === 'ready' && checksOk(p) && fresh === 0 && <span className="badge">nothing new</span>}
                      {p?.alreadyImported && <span className="badge">already imported earlier</span>}
                      {i.error && <div className="bad">{i.error}</div>}
                    </td>
                    <td>
                      {p && (
                        <button className="secondary" onClick={() => openItem(i)}>
                          Open
                        </button>
                      )}{' '}
                      {!busy && i.state !== 'uploading' && i.state !== 'committing' && (
                        <button className="secondary" onClick={() => removeItem(i.key)}>
                          Remove
                        </button>
                      )}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}

      {preview?.kind === 'ppf' && <PpfPreview p={preview} busy={busy} onCommit={commit} onChange={setPreview} setErr={setErr} />}

      {preview && preview.kind !== 'ppf' && (
        <div className="card">
          <h2 style={{ marginTop: 0 }}>
            {preview.bank} · {preview.account} · {preview.periodFrom} → {preview.periodTo} <span className="badge">{preview.status}</span>
            {preview.alreadyImported && <span className="badge">already imported earlier</span>}
          </h2>
          {preview.cardMeta && (
            <p className="muted">
              Credit card {preview.cardMeta.cardMasked} · statement {preview.cardMeta.statementDate}, due {preview.cardMeta.dueDate ?? '—'} · total due{' '}
              {inr(preview.cardMeta.totalDuePaise)}. These rows become transactions of the card. Payments you made from your savings accounts are linked to the
              statement after commit, so a paid bill is not counted again as spend.
            </p>
          )}
          <table style={{ width: 'auto', marginBottom: 12 }}>
            <tbody>
              {preview.checks.map((c) => (
                <tr key={c.name}>
                  <td className={c.ok ? 'ok' : 'bad'}>{c.ok ? '✓' : '✗'}</td>
                  <td>{c.name}</td>
                  <td className="muted">{c.detail}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="row">
            <span>
              {newRows} new · {preview.rows.length - newRows} already imported · {preview.rows.filter((r) => r.needsReview && !r.duplicate).length} need review
            </span>
            {!committed && (
              <button disabled={busy || !allOk || newRows === 0} onClick={commit}>
                Commit import
              </button>
            )}
            {committed && (
              <span className="ok">
                Inserted {preview.rowsInserted}, duplicates skipped {preview.rowsDuplicate}
              </span>
            )}
            {committed && (
              <button className="danger" disabled={busy} onClick={rollback}>
                Undo this import
              </button>
            )}
          </div>
          <table>
            <thead>
              <tr>
                <th>Date</th>
                <th>Counterparty / bank narration</th>
                <th>Description (what it was for)</th>
                <th>Type</th>
                <th>Category</th>
                <th className="num">Amount</th>
                <th className="num">Balance</th>
                <th>
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {preview.rows.map((r, i) => (
                <tr key={i} className={r.duplicate ? 'dim' : ''}>
                  <td>{r.txnDate}</td>
                  <td>
                    <b>{r.counterpartyName ?? ''}</b> <span className="muted">{r.channel}</span>
                    <div className="muted">{r.rawDescription}</div>
                  </td>
                  <td>
                    {committed || r.duplicate ? (
                      (r.description ?? '')
                    ) : (
                      <input
                        defaultValue={r.description ?? ''}
                        onBlur={(e) => e.target.value !== (r.description ?? '') && edit(i, { description: e.target.value })}
                      />
                    )}
                  </td>
                  <td>
                    {committed || r.duplicate ? (
                      r.txnType
                    ) : (
                      <select value={r.txnType} onChange={(e) => edit(i, { txnType: e.target.value })}>
                        {TXN_TYPES.map((t) => (
                          <option key={t}>{t}</option>
                        ))}
                      </select>
                    )}
                  </td>
                  <td>
                    {committed || r.duplicate ? (
                      (cats.data?.find((c) => c.id === r.categoryId)?.name ?? '')
                    ) : (
                      <select value={r.categoryId ?? ''} onChange={(e) => edit(i, { categoryId: e.target.value ? Number(e.target.value) : null })}>
                        <option value="">—</option>
                        {cats.data?.map((c) => (
                          <option key={c.id} value={c.id}>
                            {c.name}
                          </option>
                        ))}
                      </select>
                    )}
                  </td>
                  <td className={'num ' + r.direction}>
                    {r.direction === 'debit' ? '-' : '+'}
                    {inr(r.amountPaise)}
                  </td>
                  <td className="num">{inr(r.balanceAfterPaise)}</td>
                  <td>
                    {r.duplicate ? (
                      <>
                        <span className="badge">duplicate</span>
                        {r.narrationDiffers && (
                          <span className="badge review" title={`Already imported as: ${r.existingNarration ?? ''}`}>
                            narration differs
                          </span>
                        )}
                      </>
                    ) : r.needsReview ? (
                      <span className="badge review">review</span>
                    ) : r.suggestedBy ? (
                      <span className="badge" title={`Type and category suggested from ${r.suggestedBy}`}>
                        {r.suggestedBy}
                      </span>
                    ) : null}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {preview?.kind === 'bank' && preview.cardMeta && committed && <CardReview onChanged={() => accounts.reload()} />}

      <h2>Import history</h2>
      <table>
        <thead>
          <tr>
            <th>#</th>
            <th>Account</th>
            <th>File</th>
            <th>Period</th>
            <th className="num">Parsed</th>
            <th className="num">Inserted</th>
            <th className="num">Duplicates</th>
            <th>Status</th>
            <th>
              <span className="sr-only">Actions</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {history.data?.map((h) => (
            <tr key={h.kind + h.id}>
              <td>{h.id}</td>
              <td>
                {h.account}
                {h.kind === 'ppf' && (
                  <>
                    {' '}
                    <span className="badge inv">PPF</span>
                  </>
                )}
              </td>
              <td>{h.fileName}</td>
              <td>
                {h.periodFrom} → {h.periodTo}
              </td>
              <td className="num">{h.rowsParsed}</td>
              <td className="num">{h.rowsInserted}</td>
              <td className="num">{h.rowsDuplicate}</td>
              <td>{h.status === 'previewed' ? <span className="bad">Not imported: preview only</span> : h.status}</td>
              <td>
                <button className="secondary" onClick={() => open(h)}>
                  Open
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  )
}

const PPF_KIND: Record<string, string> = { deposit: 'Deposit', interest: 'Interest', withdrawal: 'Withdrawal', loan: 'Loan', loan_repayment: 'Loan repayment' }

/** Preview of a PPF account statement: these rows become the PPF holding's ledger, not bank transactions. */
function PpfPreview({
  p,
  busy,
  onCommit,
  onChange,
  setErr,
}: {
  p: PpfPreviewData
  busy: boolean
  onCommit: () => void
  onChange: (p: ImportPreview) => void
  setErr: (s: string | null) => void
}) {
  const allOk = p.checks?.every((c) => c.ok)
  const committed = p.status === 'committed'
  const fresh = p.rows.filter((r) => !r.duplicate)
  const sum = (k: string) => fresh.filter((r) => r.kind === k).reduce((a, r) => a + r.amountPaise, 0)
  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>
        SBI PPF ••{p.accountLast4} · {p.periodFrom} → {p.periodTo} <span className="badge">{p.status}</span>
        {p.alreadyImported && <span className="badge">already imported earlier</span>}
      </h2>
      <div className="row">
        <label>
          Import into holding
          {committed ? (
            <b>{p.holding}</b>
          ) : (
            <select
              value={p.investmentId ?? ''}
              onChange={async (e) => {
                try {
                  onChange(await api<ImportPreview>(`/ppf-imports/${p.id}`, json('PATCH', { investmentId: e.target.value || null })))
                  setErr(null)
                } catch (x) {
                  setErr(errMsg(x))
                }
              }}
            >
              {p.holdingOptions?.map((o) => (
                <option key={o.id} value={o.id}>
                  {o.name}
                </option>
              ))}
              <option value="">New holding: SBI PPF ••{p.accountLast4}</option>
            </select>
          )}
        </label>
      </div>
      <p className="muted">
        Opened {p.openDate} · rate on statement {p.interestRateBps != null ? (p.interestRateBps / 100).toFixed(2) + '%' : '—'} · balance {inr(p.closingPaise)}{' '}
        on {p.statementDate}. These rows become the PPF account's ledger; they are not added to your bank transactions, so deposits are not counted twice. After
        commit, each deposit is paired with the savings-account debit that paid for it, and that debit is linked to the holding (like a self transfer).
      </p>
      <table style={{ width: 'auto', marginBottom: 12 }}>
        <tbody>
          {p.checks.map((c) => (
            <tr key={c.name}>
              <td className={c.ok ? 'ok' : 'bad'}>{c.ok ? '✓' : '✗'}</td>
              <td>{c.name}</td>
              <td className="muted">{c.detail}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <div className="row">
        <span>
          {fresh.length} new ({inr(sum('deposit'))} deposits · {inr(sum('interest'))} interest) · {p.rows.length - fresh.length} already imported
        </span>
        {!committed && (
          <button disabled={busy || !allOk || fresh.length === 0} onClick={onCommit}>
            Commit import
          </button>
        )}
        {committed && (
          <span className="ok">
            Inserted {p.rowsInserted}, duplicates skipped {p.rowsDuplicate}. See it under Investments → PPF.
          </span>
        )}
      </div>
      <table>
        <thead>
          <tr>
            <th>Date</th>
            <th>Type</th>
            <th>Paid from</th>
            <th>Statement narration</th>
            <th className="num">Amount</th>
            <th className="num">Balance</th>
            <th>
              <span className="sr-only">Actions</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {p.rows.map((r, i) => (
            <tr key={i} className={r.duplicate ? 'dim' : ''}>
              <td>{r.date}</td>
              <td>{PPF_KIND[r.kind] ?? r.kind}</td>
              <td className="muted">{[r.sourceChannel, r.sourceBank, r.sourceAccountLast4 && '••' + r.sourceAccountLast4].filter(Boolean).join(' · ')}</td>
              <td className="muted">{r.rawDescription}</td>
              <td className={'num ' + r.direction}>
                {r.direction === 'debit' ? '-' : '+'}
                {inr(r.amountPaise)}
              </td>
              <td className="num">{inr(r.balanceAfterPaise)}</td>
              <td>{r.duplicate && <span className="badge">duplicate</span>}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
