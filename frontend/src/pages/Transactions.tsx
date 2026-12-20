import { Fragment, useEffect, useMemo, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, inr, json, TXN_TYPES, useApi, uuid, errMsg } from '../api'
import { activatable } from '../a11y'
import type { Account, Category, InvestmentRow, LinkResult, TransactionList, TransferCandidate, TxnRow } from '../types'
import { CardLink } from './Cards'
import { downloadCsv, rupees, toCsv } from '../csv'

const PAGE = 100

export default function Transactions() {
  const [sp, setSp] = useSearchParams()
  const accounts = useApi<Account[]>('/accounts')
  const cats = useApi<Category[]>('/categories')
  const holdings = useApi<InvestmentRow[]>('/investments')
  const [offset, setOffset] = useState(0)
  const query = useMemo(() => {
    const q = new URLSearchParams()
    for (const k of [
      'accountId',
      'txnType',
      'categoryId',
      'channel',
      'from',
      'to',
      'search',
      'needsReview',
      'flagged',
      'investmentId',
      'unlinkedInvestment',
      'id',
      'sort',
    ])
      if (sp.get(k)) q.set(k, sp.get(k)!)
    q.set('limit', String(PAGE))
    q.set('offset', String(offset))
    return q.toString()
  }, [sp, offset])
  const { data, error, reload } = useApi<TransactionList<TxnRow>>('/transactions?' + query)
  const [open, setOpen] = useState<number | null>(null)
  const [detail, setDetail] = useState<TxnRow | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [adding, setAdding] = useState(false)
  const [addingMissing, setAddingMissing] = useState(false)
  const [linking, setLinking] = useState(false)

  const set = (k: string, v: string) => {
    const n = new URLSearchParams(sp)
    if (v) n.set(k, v)
    else n.delete(k)
    setSp(n)
    setOffset(0)
  }
  const toggle = async (id: number) => {
    if (open === id) {
      setOpen(null)
      return
    }
    setOpen(id)
    setDetail(await api<TxnRow>('/transactions/' + id))
  }
  const patch = async (id: number, body: Record<string, unknown>) => {
    try {
      setDetail(await api<TxnRow>('/transactions/' + id, json('PATCH', body)))
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  // flag / resolve straight from the table row, without opening it
  const quickFlag = async (t: TxnRow) => {
    try {
      const d = t.flaggedAt
        ? await api<TxnRow>(`/transactions/${t.id}/flag`, { method: 'DELETE' })
        : await api<TxnRow>(`/transactions/${t.id}/flag`, json('PUT', {}))
      if (open === t.id) setDetail(d)
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  // deep link / ID filter: /transactions?id=377 opens that transaction's editor straight away
  const wantedId = sp.get('id')
  useEffect(() => {
    if (wantedId && data?.items.length === 1 && String(data.items[0].id) === wantedId && open !== data.items[0].id) toggle(data.items[0].id)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [wantedId, data])
  // Every row matching the current filters (not just this page), as a CSV spreadsheets can total.
  const exportCsv = async () => {
    try {
      const rows: TxnRow[] = []
      const q = new URLSearchParams(query)
      q.set('limit', '500')
      for (let off = 0; ; off += 500) {
        q.set('offset', String(off))
        const page = await api<TransactionList<TxnRow>>('/transactions?' + q.toString())
        rows.push(...page.items)
        if (page.items.length < 500 || rows.length >= page.total) break
      }
      downloadCsv(
        'transactions.csv',
        toCsv(
          ['ID', 'Date', 'Account', 'Direction', 'Amount (INR)', 'Type', 'Category', 'Counterparty', 'Description', 'Channel', 'Bank ref'],
          rows.map((t) => [
            t.id,
            t.txnDate,
            t.account,
            t.direction,
            rupees(t.amountPaise),
            t.txnType,
            t.category,
            t.counterpartyName,
            t.description,
            t.channel,
            t.bankRef,
          ]),
        ),
      )
      setErr(null)
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const [pairMsg, setPairMsg] = useState<string | null>(null)
  const [unpaired, setUnpaired] = useState<TxnRow[]>([])
  const pairTransfers = async () => {
    try {
      const r = await api<{ paired: number; stillUnpaired: number; unpaired: TxnRow[] }>('/transactions/match-transfers', { method: 'POST' })
      setPairMsg(
        `Paired ${r.paired} self transfer${r.paired === 1 ? '' : 's'}. ${r.stillUnpaired} still without the other side — open one and use “Link other side”.`,
      )
      setUnpaired(r.unpaired ?? [])
      setErr(null)
      reload()
      if (open) api<TxnRow>('/transactions/' + open).then(setDetail)
    } catch (e) {
      setErr(errMsg(e))
    }
  }

  return (
    <>
      <h1>Transactions</h1>
      {(error || err) && <div className="error">{error || err}</div>}
      <div className="row">
        <label>
          Account
          <select value={sp.get('accountId') ?? ''} onChange={(e) => set('accountId', e.target.value)}>
            <option value="">All</option>
            {accounts.data?.map((a) => (
              <option key={a.id} value={a.id}>
                {a.displayName}
              </option>
            ))}
          </select>
        </label>
        <label>
          Type
          <select value={sp.get('txnType') ?? ''} onChange={(e) => set('txnType', e.target.value)}>
            <option value="">All</option>
            {TXN_TYPES.map((t) => (
              <option key={t}>{t}</option>
            ))}
          </select>
        </label>
        <label>
          Category
          <select value={sp.get('categoryId') ?? ''} onChange={(e) => set('categoryId', e.target.value)}>
            <option value="">All</option>
            {cats.data?.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Channel
          <select value={sp.get('channel') ?? ''} onChange={(e) => set('channel', e.target.value)}>
            <option value="">All</option>
            {['UPI', 'UPI_AUTOPAY', 'NEFT', 'IMPS', 'RTGS', 'ACH', 'BILLPAY', 'FD', 'YONO_TRF', 'CASH', 'OTHER'].map((t) => (
              <option key={t}>{t}</option>
            ))}
          </select>
        </label>
        <label>
          From
          <input type="date" value={sp.get('from') ?? ''} onChange={(e) => set('from', e.target.value)} />
        </label>
        <label>
          To
          <input type="date" value={sp.get('to') ?? ''} onChange={(e) => set('to', e.target.value)} />
        </label>
        <label>
          Sort by date
          <select value={sp.get('sort') ?? ''} onChange={(e) => set('sort', e.target.value)}>
            <option value="">Newest first</option>
            <option value="asc">Oldest first</option>
          </select>
        </label>
        <label>
          ID
          <input
            style={{ width: 80 }}
            inputMode="numeric"
            value={sp.get('id') ?? ''}
            onChange={(e) => set('id', e.target.value.replace(/\D/g, ''))}
            placeholder="#"
          />
        </label>
        <label>
          Search
          <input value={sp.get('search') ?? ''} onChange={(e) => set('search', e.target.value)} placeholder="name, note, narration" />
        </label>
        <label style={{ flexDirection: 'row', alignItems: 'center' }} title="Rows the import rules were unsure about">
          <input type="checkbox" checked={sp.get('needsReview') === '1'} onChange={(e) => set('needsReview', e.target.checked ? '1' : '')} /> Needs review
        </label>
        <button
          className={sp.get('flagged') === '1' ? '' : 'secondary'}
          title="Rows you flagged to come back to"
          onClick={() => set('flagged', sp.get('flagged') === '1' ? '' : '1')}
        >
          ⚑ Flagged{data ? ` (${data.flaggedCount})` : ''}
        </button>
        <button onClick={() => setAdding(true)}>+ Cash transaction</button>
        <button className="secondary" title="A transaction your bank statement left out" onClick={() => setAddingMissing(true)}>
          + Missing bank row
        </button>
        <button className="secondary" title="Download every row matching the filters as CSV" onClick={exportCsv}>
          Export CSV
        </button>
        <button className="secondary" onClick={() => setLinking(true)}>
          Link by ID
        </button>
        <button className="secondary" title="Pair self-transfer rows on both sides (same amount, opposite direction, a few days apart)" onClick={pairTransfers}>
          ⇄ Pair self transfers
        </button>
      </div>
      {pairMsg && (
        <div className="muted" style={{ marginBottom: 10 }}>
          {pairMsg}
        </div>
      )}
      {unpaired.length > 0 && (
        <table style={{ marginBottom: 14 }}>
          <thead>
            <tr>
              <th>ID</th>
              <th>Date</th>
              <th>Account</th>
              <th>Counterparty</th>
              <th>Description</th>
              <th>Channel</th>
              <th className="num">Amount</th>
              <th>
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {unpaired.map((t) => (
              <tr key={t.id}>
                <td className="muted">#{t.id}</td>
                <td>{t.txnDate}</td>
                <td>{t.account}</td>
                <td>
                  {t.counterpartyName}
                  <div className="muted">{t.counterpartyVpa}</div>
                </td>
                <td>{t.description}</td>
                <td>{t.channel}</td>
                <td className={'num ' + t.direction}>
                  {t.direction === 'debit' ? '-' : '+'}
                  {inr(t.amountPaise)}
                </td>
                <td>
                  <button
                    className="secondary"
                    onClick={() => {
                      const n = new URLSearchParams()
                      n.set('id', String(t.id))
                      setSp(n)
                      setOffset(0)
                    }}
                  >
                    Open &amp; link
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {linking && (
        <BulkLink
          holdings={holdings.data ?? []}
          reloadHoldings={holdings.reload}
          onChanged={() => {
            reload()
            setOpen(null)
          }}
          onDone={() => setLinking(false)}
        />
      )}
      {addingMissing && (
        <MissingForm
          cats={cats.data ?? []}
          accounts={accounts.data ?? []}
          onDone={() => {
            setAddingMissing(false)
            reload()
            accounts.reload()
          }}
        />
      )}
      {adding && (
        <CashForm
          cats={cats.data ?? []}
          onDone={() => {
            setAdding(false)
            reload()
            accounts.reload()
          }}
        />
      )}

      <table>
        <thead>
          <tr>
            <th title="Flag for review">⚑</th>
            <th>ID</th>
            <th>Date</th>
            <th>Account</th>
            <th>Counterparty</th>
            <th>Description</th>
            <th>Type</th>
            <th>Category</th>
            <th className="num">Amount</th>
            <th className="num">Balance</th>
          </tr>
        </thead>
        <tbody>
          {data?.items.map((t) => (
            <Fragment key={t.id}>
              <tr {...activatable(() => toggle(t.id), open === t.id)} style={{ cursor: 'pointer' }} className={t.flaggedAt ? 'flagged' : undefined}>
                <td>
                  <button
                    className={'flag-btn' + (t.flaggedAt ? ' on' : '')}
                    title={t.flaggedAt ? 'Flagged for review — click to resolve' : 'Flag for review'}
                    onClick={(e) => {
                      e.stopPropagation()
                      quickFlag(t)
                    }}
                  >
                    ⚑
                  </button>
                </td>
                <td className="muted">#{t.id}</td>
                <td>{t.txnDate}</td>
                <td>{t.account}</td>
                <td>
                  {t.counterpartyName}
                  <div className="muted">{t.counterpartyVpa}</div>
                </td>
                <td>
                  {t.description}
                  {t.reviewNote && <div className="review-note">⚑ {t.reviewNote}</div>}
                </td>
                <td>
                  <TypeBadge t={t} />
                </td>
                <td>{t.category}</td>
                <td className={'num ' + t.direction}>
                  {t.direction === 'debit' ? '-' : '+'}
                  {inr(t.amountPaise)}
                </td>
                <td className="num">{inr(t.balanceAfterPaise)}</td>
              </tr>
              {open === t.id && detail && (
                <tr>
                  <td colSpan={10}>
                    <Detail
                      t={detail}
                      cats={cats.data ?? []}
                      holdings={holdings.data ?? []}
                      reloadHoldings={holdings.reload}
                      patch={(b) => patch(t.id, b)}
                      reload={() => {
                        reload()
                        api<TxnRow>('/transactions/' + t.id).then(setDetail)
                      }}
                    />
                  </td>
                </tr>
              )}
            </Fragment>
          ))}
        </tbody>
      </table>
      <div className="row" style={{ marginTop: 10 }}>
        <button className="secondary" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - PAGE))}>
          Previous
        </button>
        <span className="muted">{data ? `${offset + 1}–${Math.min(offset + PAGE, data.total)} of ${data.total}` : ''}</span>
        <button className="secondary" disabled={!data || offset + PAGE >= data.total} onClick={() => setOffset(offset + PAGE)}>
          Next
        </button>
      </div>
    </>
  )
}

function TypeBadge({ t }: { t: TxnRow }) {
  if (t.txnType === 'self_transfer')
    return (
      <>
        <span className="badge self">Self transfer</span>
        <div className="muted">
          {t.peerId ? (
            <>
              {t.direction === 'debit' ? '→' : '←'} {t.peerAccount}
            </>
          ) : (
            'other side not yet imported'
          )}
        </div>
      </>
    )
  if (t.txnType === 'investment' || t.txnType === 'investment_redemption' || t.investmentId)
    return (
      <Link to={`/investments`} className="badge inv" onClick={(e) => e.stopPropagation()}>
        {t.txnType === 'investment' ? 'Invested' : t.txnType === 'investment_redemption' ? 'Redeemed' : 'Returns'}
        {t.investmentName ? ' · ' + t.investmentName : ''}
      </Link>
    )
  return (
    <>
      {t.txnType === 'cc_payment' ? <span className="badge cc">Card bill</span> : <span className="badge">{t.txnType}</span>}
      {t.needsReview ? <span className="badge review">review</span> : null}
    </>
  )
}

function Detail({
  t,
  cats,
  holdings,
  reloadHoldings,
  patch,
  reload,
}: {
  t: TxnRow
  cats: Category[]
  holdings: InvestmentRow[]
  reloadHoldings: () => void
  patch: (b: Record<string, unknown>) => void
  reload: () => void
}) {
  const bank = t.source === 'bank_import'
  const [desc, setDesc] = useState(t.description ?? '')
  const [msg, setMsg] = useState<string | null>(null)
  const applyAll = async () => {
    try {
      await api(`/transactions/${t.id}/apply-to-counterparty`, { method: 'POST' })
      setMsg('Rule saved and applied to matching rows you have not edited by hand.')
      reload()
    } catch (e) {
      setMsg(errMsg(e))
    }
  }
  return (
    <div className="card" style={{ margin: 6 }}>
      <div className="row">
        <label>
          What was it for?
          <input
            style={{ width: 280 }}
            value={desc}
            onChange={(e) => setDesc(e.target.value)}
            onBlur={() => desc !== (t.description ?? '') && patch({ description: desc })}
          />
        </label>
        <label>
          Type
          <select value={t.txnType} onChange={(e) => patch({ txnType: e.target.value })}>
            {TXN_TYPES.map((x) => (
              <option key={x}>{x}</option>
            ))}
          </select>
        </label>
        <label>
          Category
          <select value={t.categoryId ?? ''} onChange={(e) => patch({ categoryId: e.target.value ? Number(e.target.value) : null })}>
            <option value="">—</option>
            {cats.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        {t.counterpartyName && (
          <button className="secondary" onClick={applyAll}>
            Apply to all from {t.counterpartyName}
          </button>
        )}
        {!bank && (
          <button className="secondary" onClick={() => api('/transactions/' + t.id, { method: 'DELETE' }).then(reload)}>
            Delete
          </button>
        )}
      </div>
      <ReviewFlag key={t.id + ':' + (t.flaggedAt ?? '')} t={t} reload={reload} />
      <CardLink key={'card' + t.id + ':' + t.txnType} t={t} reload={reload} />
      {t.txnType === 'self_transfer' && <TransferLink key={t.id + ':' + (t.peerId ?? '')} t={t} reload={reload} />}
      {(t.txnType === 'investment' || t.txnType === 'investment_redemption' || t.investmentId) && (
        <HoldingPicker t={t} holdings={holdings} reloadHoldings={reloadHoldings} patch={patch} />
      )}
      {msg && <div className="muted">{msg}</div>}
      <div className="muted">
        {bank ? (
          <span className="locked">🔒 Amount, dates, account, payee and bank narration are locked on imported rows.</span>
        ) : (
          'Cash entry: fully editable (amount, date and direction via the API).'
        )}
      </div>
      <div className="muted">
        Transaction ID <b>#{t.id}</b> (use it in “Link by ID” or the API: PATCH /api/transactions/{t.id})
      </div>
      {t.rawDescription && (
        <p>
          <b>Bank narration:</b> {t.rawDescription}
        </p>
      )}
      <div className="muted">
        {t.upiRrn && <>RRN {t.upiRrn} · </>}
        {t.bankRef && <>ref {t.bankRef} · </>}
        {t.channel}
        {t.importId ? <> · import #{t.importId}</> : null}
        {t.valueDate && <> · value date {t.valueDate}</>}
        {t.upiNote && <> · note “{t.upiNote}”</>}
      </div>
      {t.edits && t.edits.length > 0 && (
        <>
          <h2>Edit history</h2>
          <table>
            <tbody>
              {t.edits.map((e, i) => (
                <tr key={i}>
                  <td>{e.editedAt}</td>
                  <td>{e.field}</td>
                  <td>
                    {e.oldValue ?? '—'} → {e.newValue ?? '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  )
}

/** Show / set the other side of a self transfer: suggested rows from your other accounts, or any row by its ID. */
function TransferLink({ t, reload }: { t: TxnRow; reload: () => void }) {
  const [cands, setCands] = useState<TransferCandidate[] | null>(null)
  const [peer, setPeer] = useState('')
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => {
    if (!t.peerId)
      api<TransferCandidate[]>(`/transactions/${t.id}/transfer-candidates`)
        .then(setCands)
        .catch((e) => setErr(errMsg(e)))
  }, [t.id, t.peerId])
  const call = async (init: RequestInit) => {
    try {
      await api(`/transactions/${t.id}/transfer-link`, init)
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const link = (id: string | number) => call(json('POST', { peerId: String(id) }))
  if (t.peerId)
    return (
      <div className="row review-box">
        <span>
          ⇄ Other side: <b>#{t.peerId}</b> in {t.peerAccount}
        </span>
        <button className="secondary" onClick={() => call({ method: 'DELETE' })}>
          Unlink
        </button>
        {err && <div className="error">{err}</div>}
      </div>
    )
  return (
    <div className="review-box" style={{ marginBottom: 10 }}>
      <b>Link other side</b>{' '}
      <span className="muted">
        — the matching {t.direction === 'debit' ? 'credit' : 'debit'} of {inr(t.amountPaise)} in your other account
      </span>
      {cands === null ? (
        <div className="muted">Looking…</div>
      ) : cands.length === 0 ? (
        <div className="muted">
          No unlinked {inr(t.amountPaise)} {t.direction === 'debit' ? 'credit' : 'debit'} within 10 days in your other accounts. If it is in a statement you
          haven’t imported, import it; otherwise link by ID below.
        </div>
      ) : (
        <table>
          <tbody>
            {cands.map((c) => (
              <tr key={c.id}>
                <td>#{c.id}</td>
                <td>
                  {c.txnDate}
                  {c.dayGap ? <span className="muted"> ({c.dayGap}d apart)</span> : null}
                </td>
                <td>{c.account}</td>
                <td>{c.txnType === 'self_transfer' ? <span className="badge self">self transfer</span> : <span className="badge">{c.txnType}</span>}</td>
                <td className="muted">{c.counterpartyName ?? c.rawDescription}</td>
                <td>
                  <button onClick={() => link(c.id)}>Link</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <div className="row" style={{ marginTop: 6, marginBottom: 0 }}>
        <label>
          …or by transaction ID
          <input
            style={{ width: 100 }}
            value={peer}
            placeholder="#"
            onChange={(e) => setPeer(e.target.value.replace(/[^\d#]/g, ''))}
            onKeyDown={(e) => e.key === 'Enter' && peer && link(peer)}
          />
        </label>
        <button className="secondary" disabled={!peer} onClick={() => link(peer)}>
          Link
        </button>
      </div>
      {err && <div className="error">{err}</div>}
    </div>
  )
}

/** Flag this row to come back to later (with an optional note), or resolve it once it is dealt with. */
function ReviewFlag({ t, reload }: { t: TxnRow; reload: () => void }) {
  const [note, setNote] = useState(t.reviewNote ?? '')
  const [err, setErr] = useState<string | null>(null)
  const call = async (init: RequestInit) => {
    try {
      await api(`/transactions/${t.id}/flag`, init)
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const flag = () => call(json('PUT', { note }))
  return (
    <div className={'row review-box' + (t.flaggedAt ? ' on' : '')}>
      <label>
        {t.flaggedAt ? `⚑ Flagged for review since ${t.flaggedAt.slice(0, 10)}` : 'Flag for review — note to self (optional)'}
        <input
          style={{ width: 320 }}
          value={note}
          placeholder="e.g. ask if this was split, check the bill"
          onChange={(e) => setNote(e.target.value)}
          onKeyDown={(e) => e.key === 'Enter' && flag()}
          onBlur={() => t.flaggedAt && note !== (t.reviewNote ?? '') && flag()}
        />
      </label>
      {t.flaggedAt ? (
        <button onClick={() => call({ method: 'DELETE' })}>✓ Mark resolved</button>
      ) : (
        <button className="secondary" onClick={flag}>
          ⚑ Flag for review
        </button>
      )}
      {err && <div className="error">{err}</div>}
    </div>
  )
}

const KINDS: Record<string, string> = {
  fd: 'Fixed deposit',
  rd: 'Recurring deposit',
  ppf: 'PPF',
  ssa: 'SSA',
  stocks: 'Shares',
  mutual_fund: 'Mutual fund',
  nps: 'NPS',
  broker_cash: 'Broker',
  family: 'Family',
  other: 'Other',
}

/** Choose which holding an investment row belongs to, or create a new holding on the spot. */
function HoldingPicker({
  t,
  holdings,
  reloadHoldings,
  patch,
}: {
  t: TxnRow
  holdings: InvestmentRow[]
  reloadHoldings: () => void
  patch: (b: Record<string, unknown>) => void
}) {
  const [creating, setCreating] = useState(false)
  const [requestId] = useState(uuid)
  const [f, setF] = useState({ kind: 'mutual_fund', institution: '', name: '' })
  const [err, setErr] = useState<string | null>(null)
  const create = async () => {
    try {
      const h = await api<{ id: number }>('/investments', json('POST', { ...f, clientRequestId: requestId }))
      reloadHoldings()
      setCreating(false)
      patch({ investmentId: h.id })
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <div className="row" style={{ marginTop: 8 }}>
      <label>
        Holding
        <select
          value={t.investmentId ?? ''}
          onChange={(e) => (e.target.value === 'new' ? setCreating(true) : patch({ investmentId: e.target.value ? Number(e.target.value) : null }))}
        >
          <option value="">— not linked (won't show in Investments) —</option>
          {holdings.map((h) => (
            <option key={h.id} value={h.id}>
              {h.name}
            </option>
          ))}
          <option value="new">+ New holding…</option>
        </select>
      </label>
      {creating && (
        <>
          <label>
            Kind
            <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
              {Object.entries(KINDS).map(([k, l]) => (
                <option key={k} value={k}>
                  {l}
                </option>
              ))}
            </select>
          </label>
          <label>
            Institution
            <input value={f.institution} onChange={(e) => setF({ ...f, institution: e.target.value })} />
          </label>
          <label>
            Name
            <input value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />
          </label>
          <button disabled={!f.institution || !f.name} onClick={create}>
            Create &amp; link
          </button>
          <button className="secondary" onClick={() => setCreating(false)}>
            Cancel
          </button>
        </>
      )}
      {err && <div className="error">{err}</div>}
    </div>
  )
}

/** Link / unlink many transactions to a holding by ID. "377, 378, 380-382" and "#377" are all fine.
 *  Shows every typed ID as it is in the database right now, and what the change will do to it. */
export function BulkLink({
  holdings,
  reloadHoldings,
  fixedHolding,
  fixedName,
  fixedKind,
  onChanged,
  onDone,
}: {
  holdings: Pick<InvestmentRow, 'id' | 'name' | 'kind'>[]
  reloadHoldings: () => void
  fixedHolding?: number
  fixedName?: string
  fixedKind?: string
  onChanged: () => void
  onDone: () => void
}) {
  const [text, setText] = useState('')
  const [holding, setHolding] = useState<string>(fixedHolding ? String(fixedHolding) : '')
  const [setType, setSetType] = useState(true)
  const [msg, setMsg] = useState<string | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [rows, setRows] = useState<TxnRow[] | null>(null)
  const [tick, setTick] = useState(0)
  const parse = (s: string): number[] => {
    const out: number[] = []
    for (const part of s
      .split(/[\s,;]+/)
      .map((x) => x.replace('#', ''))
      .filter(Boolean)) {
      const m = part.match(/^(\d+)-(\d+)$/)
      if (m) {
        const a = Number(m[1]),
          b = Number(m[2])
        if (b >= a && b - a <= 500) for (let i = a; i <= b; i++) out.push(i)
      } else if (/^\d+$/.test(part)) out.push(Number(part))
    }
    return [...new Set(out)]
  }
  const ids = parse(text)
  const idKey = ids.join(',')
  // live preview: the rows exactly as stored now (re-read after every change)
  useEffect(() => {
    if (!idKey) {
      setRows(null)
      return
    }
    let alive = true
    const h = setTimeout(() => {
      api<TxnRow[]>('/transactions/by-ids?ids=' + idKey)
        .then((r) => alive && setRows(r))
        .catch((e) => alive && setErr(errMsg(e)))
    }, 250)
    return () => {
      alive = false
      clearTimeout(h)
    }
  }, [idKey, tick])

  const target = holding ? (fixedHolding ? { name: fixedName, kind: fixedKind } : holdings.find((h) => String(h.id) === holding)) : null
  // mirrors TransactionController.autoType
  const newType = (r: TxnRow) => {
    if (!holding || !setType) return r.txnType
    if (['investment', 'investment_redemption', 'interest'].includes(r.txnType)) return r.txnType
    if (r.txnType === 'income' && target?.kind !== 'family') return r.txnType
    return r.direction === 'debit' ? 'investment' : 'investment_redemption'
  }
  const found = new Map((rows ?? []).map((r) => [r.id, r]))
  const missing = rows ? ids.filter((i) => !found.has(i)) : []

  const run = async () => {
    try {
      const r = await api<LinkResult>(
        '/transactions/link-investment',
        json('POST', { ids, investmentId: holding || null, txnType: holding && setType ? 'auto' : undefined }),
      )
      reloadHoldings()
      onChanged()
      setTick((x) => x + 1)
      const bits = [`${r.updated.length} updated`]
      if (r.missing.length) bits.push(`not found: ${r.missing.map((x: number) => '#' + x).join(', ')}`)
      if (r.notCounted.length)
        bits.push(`not counted in totals (type is not investment/redemption/income/interest): ${r.notCounted.map((x: number) => '#' + x).join(', ')}`)
      setMsg(bits.join(' · ') + ' — the table below now shows the saved state')
      setErr(null)
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <div className="card">
      {err && <div className="error">{err}</div>}
      {msg && <div className="muted">{msg}</div>}
      <div className="row">
        <label>
          Transaction IDs
          <input
            style={{ width: 280 }}
            value={text}
            onChange={(e) => {
              setText(e.target.value)
              setMsg(null)
            }}
            placeholder="377, 378, 380-382"
          />
        </label>
        {!fixedHolding && (
          <label>
            Holding
            <select value={holding} onChange={(e) => setHolding(e.target.value)}>
              <option value="">— unlink —</option>
              {holdings.map((h) => (
                <option key={h.id} value={h.id}>
                  {h.name}
                </option>
              ))}
            </select>
          </label>
        )}
        {holding && (
          <label style={{ flexDirection: 'row', alignItems: 'center' }}>
            <input type="checkbox" checked={setType} onChange={(e) => setSetType(e.target.checked)} /> Also set type (money out → investment, money back →
            redemption)
          </label>
        )}
        <button disabled={ids.length === 0 || (rows !== null && rows.length === 0)} onClick={run}>
          {holding ? `Link ${rows ? rows.length : ids.length}` : `Unlink ${rows ? rows.length : ids.length}`}
        </button>
        <button className="secondary" onClick={onDone}>
          Close
        </button>
      </div>
      {missing.length > 0 && <div className="error">No such transaction: {missing.map((i) => '#' + i).join(', ')}</div>}
      {rows && rows.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>ID</th>
              <th>Date</th>
              <th>Counterparty</th>
              <th className="num">Amount</th>
              <th>Type now</th>
              <th>Holding now</th>
              <th>After this change</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => {
              const nt = newType(r),
                nh = holding ? (target?.name ?? '') : null
              const same = (r.investmentId ?? null) === (holding ? Number(holding) : null) && nt === r.txnType
              return (
                <tr key={r.id}>
                  <td className="muted">#{r.id}</td>
                  <td>{r.txnDate}</td>
                  <td>{r.counterpartyName ?? r.description}</td>
                  <td className={'num ' + r.direction}>
                    {r.direction === 'debit' ? '-' : '+'}
                    {inr(r.amountPaise)}
                  </td>
                  <td>{r.txnType}</td>
                  <td>{r.investmentName ?? '— not linked —'}</td>
                  <td>
                    {same ? (
                      <span className="muted">no change</span>
                    ) : (
                      <>
                        {nt !== r.txnType && <>{nt} · </>}
                        {nh === null ? 'unlinked' : nh}
                      </>
                    )}
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
    </div>
  )
}

function CashForm({ cats, onDone }: { cats: Category[]; onDone: () => void }) {
  // one UUID per opened form: double clicks / retries cannot create duplicates
  const [requestId] = useState(uuid)
  const [f, setF] = useState({ date: new Date().toISOString().slice(0, 10), amount: '', direction: 'spent', categoryId: '', payee: '', description: '' })
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const submit = async () => {
    setBusy(true)
    try {
      await api('/cash', json('POST', { ...f, clientRequestId: requestId }))
      onDone()
    } catch (e) {
      setErr(errMsg(e))
      setBusy(false)
    }
  }
  return (
    <div className="card">
      {err && <div className="error">{err}</div>}
      <div className="row">
        <label>
          Date
          <input type="date" value={f.date} onChange={(e) => setF({ ...f, date: e.target.value })} />
        </label>
        <label>
          Amount (₹)
          <input inputMode="decimal" value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} />
        </label>
        <label>
          Direction
          <select value={f.direction} onChange={(e) => setF({ ...f, direction: e.target.value })}>
            <option value="spent">Spent</option>
            <option value="received">Received</option>
          </select>
        </label>
        <label>
          Category
          <select value={f.categoryId} onChange={(e) => setF({ ...f, categoryId: e.target.value })}>
            <option value="">—</option>
            {cats.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Payee
          <input value={f.payee} onChange={(e) => setF({ ...f, payee: e.target.value })} />
        </label>
        <label>
          Description
          <input value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} />
        </label>
        <button disabled={busy || !f.amount} onClick={submit}>
          Save
        </button>
        <button className="secondary" onClick={onDone}>
          Cancel
        </button>
      </div>
    </div>
  )
}

/** A row the statement is missing (G-DATA-02): stored as a manual, flagged row with the reason, never as a bank row. */
function MissingForm({ cats, accounts, onDone }: { cats: Category[]; accounts: Account[]; onDone: () => void }) {
  const [requestId] = useState(uuid)
  const [f, setF] = useState({
    accountId: accounts.find((a) => a.kind !== 'cash')?.id.toString() ?? accounts[0]?.id.toString() ?? '',
    date: new Date().toISOString().slice(0, 10),
    amount: '',
    direction: 'debit',
    categoryId: '',
    payee: '',
    description: '',
    reason: '',
  })
  const [err, setErr] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const submit = async () => {
    setBusy(true)
    try {
      await api('/transactions/missing', json('POST', { ...f, clientRequestId: requestId }))
      onDone()
    } catch (e) {
      setErr(errMsg(e))
      setBusy(false)
    }
  }
  return (
    <div className="card" role="group" aria-label="Add a missing bank row">
      {err && <div className="error">{err}</div>}
      <div className="row">
        <label>
          Account
          <select value={f.accountId} onChange={(e) => setF({ ...f, accountId: e.target.value })}>
            {accounts.map((a) => (
              <option key={a.id} value={a.id}>
                {a.displayName}
              </option>
            ))}
          </select>
        </label>
        <label>
          Date
          <input type="date" value={f.date} onChange={(e) => setF({ ...f, date: e.target.value })} />
        </label>
        <label>
          Amount (₹)
          <input inputMode="decimal" value={f.amount} onChange={(e) => setF({ ...f, amount: e.target.value })} />
        </label>
        <label>
          Direction
          <select value={f.direction} onChange={(e) => setF({ ...f, direction: e.target.value })}>
            <option value="debit">Money out</option>
            <option value="credit">Money in</option>
          </select>
        </label>
        <label>
          Category
          <select value={f.categoryId} onChange={(e) => setF({ ...f, categoryId: e.target.value })}>
            <option value="">—</option>
            {cats.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Payee
          <input value={f.payee} onChange={(e) => setF({ ...f, payee: e.target.value })} />
        </label>
        <label>
          Why is it missing?
          <input value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} />
        </label>
        <button disabled={busy || !f.amount || !f.reason.trim()} onClick={submit}>
          Save
        </button>
        <button className="secondary" onClick={onDone}>
          Cancel
        </button>
      </div>
    </div>
  )
}
