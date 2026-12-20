import { Fragment, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, inr, json, useApi, errMsg } from '../api'
import { useConfirm } from '../components'
import type { CardLinkInfo, CardSummary, CardTxn, PaymentOption, ReviewStatement, TxnRow } from '../types'

/** Credit cards: every imported statement, what it was paid with, and payments waiting for your confirmation. */
export default function Cards() {
  const confirm = useConfirm()
  const cards = useApi<CardSummary[]>('/cards')
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  const [tick, setTick] = useState(0)
  const [open, setOpen] = useState<Set<number>>(new Set())
  const [linking, setLinking] = useState<number | null>(null)
  // The chosen card lives in the URL (?card=id), so it survives a reload or coming back from a transaction.
  const [sp, setSp] = useSearchParams()
  const selected = cards.data?.find((c) => String(c.id) === sp.get('card'))
  const shown: CardSummary[] = selected ? [selected] : (cards.data ?? [])
  const select = (id: number | null) => {
    setLinking(null)
    setSp(id === null ? {} : { card: String(id) }, { replace: true })
  }
  const unpaidOf = (c: CardSummary) => c.statements.reduce((a, s) => a + (s.unpaidPaise > 100 ? s.unpaidPaise : 0), 0)
  const unlink = async (txnId: number) => {
    if (!(await confirm('Unlink this payment from all statements? Automatic matching will leave it alone until you set it back to Automatic.', 'Unlink')))
      return
    try {
      await api(`/transactions/${txnId}/card-link`, { method: 'DELETE' })
      setErr(null)
      cards.reload()
      setTick((x) => x + 1)
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const toggle = (id: number) =>
    setOpen((o) => {
      const n = new Set(o)
      if (n.has(id)) n.delete(id)
      else n.add(id)
      return n
    })
  const rematch = async () => {
    setBusy(true)
    try {
      await api('/card-payments/match', { method: 'POST' })
      setErr(null)
      cards.reload()
      setTick((x) => x + 1)
    } catch (e) {
      setErr(errMsg(e))
    }
    setBusy(false)
  }
  return (
    <>
      <h1>Credit cards</h1>
      <p className="muted">
        Card purchases are ordinary transactions. A savings-account payment linked to a statement is covered by those rows, so it is not counted as spend again;
        a payment with no link (statement not imported, or the part you overpaid) still counts as spend, as before.
      </p>
      {(err || cards.error) && <div className="error">{err || cards.error}</div>}
      {cards.data && cards.data.length > 0 && (
        <div className="row">
          <div className="seg" role="group" aria-label="Show card">
            <button className={selected ? 'secondary' : ''} aria-pressed={!selected} onClick={() => select(null)}>
              All cards
            </button>
            {cards.data.map((c) => (
              <button key={c.id} className={selected?.id === c.id ? '' : 'secondary'} aria-pressed={selected?.id === c.id} onClick={() => select(c.id)}>
                {c.name} {c.last4 && `••${c.last4}`}
              </button>
            ))}
          </div>
          {selected && (
            <span className="muted">
              {selected.statements.length} statement{selected.statements.length === 1 ? '' : 's'} ·{' '}
              {unpaidOf(selected) > 0 ? `${inr(unpaidOf(selected))} unpaid` : 'nothing unpaid'}
            </span>
          )}
        </div>
      )}
      <CardReview key={tick} onChanged={cards.reload} statementIds={selected?.statements.map((s) => s.statementId)} />
      <div className="row">
        <button className="secondary" disabled={busy} onClick={rematch}>
          Match card payments
        </button>
        <Link to="/import">Import a card statement</Link>
      </div>
      {cards.data?.length === 0 && <p className="muted">No card statements imported yet.</p>}
      {shown.map((c) => (
        <div className="card" key={c.id}>
          <h2 style={{ marginTop: 0 }}>
            {c.name} {c.last4 && <span className="muted">••{c.last4}</span>}
          </h2>
          <table>
            <thead>
              <tr>
                <th>Statement</th>
                <th>Due date</th>
                <th className="num">Total due</th>
                <th className="num">Itemised spend (net)</th>
                <th className="num">Transactions</th>
                <th>Paid by</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {c.statements.map((s) => (
                <Fragment key={s.statementId}>
                  <tr>
                    <td>{s.statementDate}</td>
                    <td>{s.dueDate ?? ''}</td>
                    <td className="num">{inr(s.totalDuePaise)}</td>
                    <td className="num">{inr(s.netChargesPaise)}</td>
                    <td className="num">
                      {s.itemisedCount > 0 ? (
                        <button className="secondary" onClick={() => toggle(s.statementId)}>
                          {open.has(s.statementId) ? '▾' : '▸'} {s.itemisedCount}
                        </button>
                      ) : (
                        <span className="muted">0</span>
                      )}
                    </td>
                    <td>
                      {s.payments.length === 0 ? (
                        <span className="muted">—</span>
                      ) : (
                        s.payments.map((p) => (
                          <div key={p.txnId}>
                            <Link to={`/transactions?id=${p.txnId}`}>#{p.txnId}</Link> {p.txnDate} {p.account} · {inr(p.amountPaise)}
                            {p.amountPaise !== p.paymentPaise && <span className="muted"> of {inr(p.paymentPaise)}</span>}
                            {p.method === 'manual' && <span className="badge">by hand</span>}
                            {p.creditedOn && p.creditedOn !== s.statementDate && <span className="muted"> · credited on the {p.creditedOn} statement</span>}
                            {p.settlesDate && p.settlesDate !== s.statementDate && <span className="muted"> · pays the {p.settlesDate} bill</span>}{' '}
                            <button className="secondary" onClick={() => unlink(p.txnId)}>
                              Unlink
                            </button>
                          </div>
                        ))
                      )}
                      <button className="secondary" onClick={() => setLinking(linking === s.statementId ? null : s.statementId)}>
                        {linking === s.statementId ? 'Close' : 'Link a payment…'}
                      </button>
                    </td>
                    <td className={s.status === 'paid' ? 'ok' : 'bad'}>
                      {s.status}
                      {s.unpaidPaise > 100 && <span className="muted"> · {inr(s.unpaidPaise)} unpaid</span>}
                    </td>
                  </tr>
                  {linking === s.statementId && (
                    <tr>
                      <td colSpan={7}>
                        <ManualLink
                          statementId={s.statementId}
                          unpaidPaise={s.unpaidPaise}
                          onLinked={() => {
                            setLinking(null)
                            cards.reload()
                            setTick((x) => x + 1)
                          }}
                        />
                      </td>
                    </tr>
                  )}
                  {open.has(s.statementId) && (
                    <tr>
                      <td colSpan={7}>
                        <StatementTransactions statementId={s.statementId} />
                      </td>
                    </tr>
                  )}
                </Fragment>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </>
  )
}

/** The transactions itemised on one card statement, as they appear in the statement. */
function StatementTransactions({ statementId }: { statementId: number }) {
  const { data, error } = useApi<CardTxn[]>(`/card-statements/${statementId}/transactions`)
  if (error) return <div className="error">{error}</div>
  if (!data) return <span className="muted">Loading…</span>
  const spent = data.filter((t) => t.direction === 'debit').reduce((a, t) => a + t.amountPaise, 0)
  const credited = data.filter((t) => t.direction === 'credit').reduce((a, t) => a + t.amountPaise, 0)
  return (
    <table>
      <thead>
        <tr>
          <th>Date</th>
          <th>Description</th>
          <th>Category</th>
          <th>Type</th>
          <th className="num">Amount</th>
        </tr>
      </thead>
      <tbody>
        {data.map((t) => (
          <tr key={t.id}>
            <td>{t.txnDate}</td>
            <td>
              <Link to={`/transactions?id=${t.id}`}>{(t.description ?? '').slice(0, 60)}</Link>
            </td>
            <td className="muted">{t.category ?? ''}</td>
            <td className="muted">{t.txnType}</td>
            <td className={'num ' + (t.direction === 'debit' ? 'debit' : 'credit')}>
              {t.direction === 'debit' ? '-' : '+'}
              {inr(t.amountPaise)}
            </td>
          </tr>
        ))}
      </tbody>
      <tfoot>
        <tr>
          <td colSpan={4} className="muted">
            Debits {inr(spent)} · credits {inr(credited)}
          </td>
          <td className="num">{inr(spent - credited)}</td>
        </tr>
      </tfoot>
    </table>
  )
}

/**
 * Link a payment to a statement by hand, for payments automatic matching can't recognise (a different amount, split across
 * two payments, a UPI/CRED/wallet payment with no card number, an unrelated narration). Lists any savings debit with money
 * left to allocate; search by narration or amount, widen the date window, and say how much of the payment goes to this statement.
 */
function ManualLink({ statementId, unpaidPaise, onLinked }: { statementId: number; unpaidPaise: number; onLinked: () => void }) {
  const [q, setQ] = useState('')
  const [all, setAll] = useState(false)
  const confirm = useConfirm()
  const [amounts, setAmounts] = useState<Record<number, string>>({})
  const [err, setErr] = useState<string | null>(null)
  const path = `/card-statements/${statementId}/payment-options?all=${all}&q=${encodeURIComponent(q.trim())}`
  const { data, reload } = useApi<PaymentOption[]>(path)
  const link = async (o: PaymentOption) => {
    const raw = (amounts[o.txnId] ?? '').trim()
    let amountPaise: number | undefined
    if (raw) {
      const r = Number(raw.replace(/,/g, ''))
      if (!isFinite(r) || r <= 0) {
        setErr('Enter the amount in rupees, e.g. 12500 or 12,500.50')
        return
      }
      amountPaise = Math.round(r * 100)
    }
    let retype = false
    if (o.txnType !== 'cc_payment') {
      if (
        !(await confirm(
          `This payment is typed "${o.txnType}". Linking makes it a card-bill payment (it is no longer counted as ${o.txnType}, and is detached from any holding). Tag the itemised card rows instead. Continue?`,
        ))
      )
        return
      retype = true
    }
    try {
      await api(`/transactions/${o.txnId}/card-link`, json('PUT', { statementId, retype, ...(amountPaise ? { amountPaise } : {}) }))
      setErr(null)
      reload()
      onLinked()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <div className="review-box" style={{ padding: 8 }}>
      <div className="row">
        <b>Link a payment to this statement</b>
        <span className="muted">
          {unpaidPaise > 100
            ? `${inr(unpaidPaise)} still unpaid`
            : 'nothing due on this statement; a linked payment is taken in full unless you enter an amount'}
        </span>
        <input placeholder="Search narration or amount" value={q} onChange={(e) => setQ(e.target.value)} />
        <label>
          <input type="checkbox" checked={all} onChange={(e) => setAll(e.target.checked)} /> any date
        </label>
      </div>
      {err && <div className="error">{err}</div>}
      {data && data.length === 0 && (
        <p className="muted">
          No savings-account debits found{all ? '' : ' within 15 days before to 75 days after the statement; tick “any date” to look further'}.
        </p>
      )}
      {data && data.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>#</th>
              <th>Date</th>
              <th>Narration</th>
              <th>Type</th>
              <th className="num">Payment</th>
              <th className="num">Left to allocate</th>
              <th>Amount to link (₹)</th>
              <th>
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data.map((o) => (
              <tr key={o.txnId}>
                <td>
                  <Link to={`/transactions?id=${o.txnId}`}>#{o.txnId}</Link>
                </td>
                <td>{o.txnDate}</td>
                <td className="muted">{(o.description ?? '').slice(0, 60)}</td>
                <td className="muted">{o.txnType}</td>
                <td className="num debit">-{inr(o.amountPaise)}</td>
                <td className="num">{inr(o.remainingPaise)}</td>
                <td>
                  <input
                    style={{ width: 110 }}
                    placeholder={`auto (${inr(unpaidPaise > 100 ? Math.min(o.remainingPaise, unpaidPaise) : o.remainingPaise)})`}
                    value={amounts[o.txnId] ?? ''}
                    onChange={(e) => setAmounts((a) => ({ ...a, [o.txnId]: e.target.value }))}
                  />
                </td>
                <td>
                  <button onClick={() => link(o)}>Link</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <p className="muted">
        Leave the amount empty to link as much as fits. To pay one statement with two payments, link each with its own amount; one payment can also be split
        across statements.
      </p>
    </div>
  )
}

/** Statements still waiting for a payment, with the savings debits that look like it. Confirming one links it. */
export function CardReview({ onChanged, statementIds }: { onChanged?: () => void; statementIds?: number[] }) {
  const { data, reload } = useApi<ReviewStatement[]>('/card-payments/review')
  const [err, setErr] = useState<string | null>(null)
  const confirm = async (txnId: number, statementId: number) => {
    try {
      await api(`/transactions/${txnId}/card-link`, json('PUT', { statementId, retype: true }))
      setErr(null)
      reload()
      onChanged?.()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const withCandidates = (data ?? []).filter((s) => s.candidates.length > 0 && (!statementIds || statementIds.includes(s.statementId)))
  if (withCandidates.length === 0 && !err) return null
  return (
    <div className="card">
      <h2 style={{ marginTop: 0 }}>Payments to confirm</h2>
      <p className="muted">
        These savings-account debits match a card statement's unpaid amount but could not be linked automatically (no card number in the narration, or typed as
        something else). Confirming links the payment to the statement and, if needed, turns it into a card-bill payment, detaching it from any holding — then
        tag the itemised card rows (for example an insurance premium) as the investment instead. Until you confirm, such a payment is counted next to the card
        rows.
      </p>
      {err && <div className="error">{err}</div>}
      {withCandidates.map((s) => (
        <div key={s.statementId} style={{ marginBottom: 10 }}>
          <b>{s.card}</b> statement {s.statementDate} · unpaid {inr(s.unpaidPaise)}
          <table>
            <tbody>
              {s.candidates.map((c) => (
                <tr key={c.txnId}>
                  <td>
                    <Link to={`/transactions?id=${c.txnId}`}>#{c.txnId}</Link>
                  </td>
                  <td>{c.txnDate}</td>
                  <td className="muted">{(c.description ?? '').slice(0, 70)}</td>
                  <td className="num debit">-{inr(c.amountPaise)}</td>
                  <td>
                    <button onClick={() => confirm(c.txnId, s.statementId)}>Confirm: this paid the statement</button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ))}
    </div>
  )
}

/** On a transaction's detail panel: the card statement a card row belongs to, or the statement a savings payment settles. */
export function CardLink({ t, reload }: { t: TxnRow; reload: () => void }) {
  const { data, reload: reloadLink } = useApi<CardLinkInfo>(`/transactions/${t.id}/card-link`)
  const [err, setErr] = useState<string | null>(null)
  if (!data || data.role === 'none') return null
  const refresh = () => {
    reloadLink()
    reload()
  }
  const call = async (path: string, init: RequestInit) => {
    try {
      await api(`/transactions/${t.id}/${path}`, init)
      setErr(null)
      refresh()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  if (data.role === 'card')
    return (
      <div className="row review-box">
        <span>
          💳{' '}
          {data.statement ? (
            <>
              Statement <b>{data.statement.statementDate}</b> (due {data.statement.dueDate ?? '—'}, total {inr(data.statement.totalDuePaise)})
            </>
          ) : (
            'Card row'
          )}
        </span>
        {data.payments && data.payments.length > 0 && (
          <span>
            Paid by{' '}
            {data.payments.map((p) => (
              <span key={p.txnId}>
                <Link to={`/transactions?id=${p.txnId}`}>#{p.txnId}</Link> ({p.txnDate}, {inr(p.amountPaise)}){' '}
              </span>
            ))}
          </span>
        )}
        {data.pairedPaymentId && (
          <span>
            Received from <Link to={`/transactions?id=${data.pairedPaymentId}`}>#{data.pairedPaymentId}</Link>
          </span>
        )}
      </div>
    )
  const hasLinks = data.links.length > 0
  const manual = <ManualStatementPicker data={data} call={call} />
  if (!hasLinks && !data.isCardBill && data.candidates.length === 0) return <div style={{ padding: 8 }}>{manual}</div>
  return (
    <div className="review-box" style={{ padding: 8 }}>
      {hasLinks &&
        data.links.map((l) => (
          <div key={l.statementId}>
            💳 Settles <b>{l.card}</b> statement {l.statementDate} · {inr(l.amountPaise)} of {inr(l.totalDuePaise)} · {l.itemisedCount} itemised transactions
            {l.locked ? <span className="badge">by hand</span> : null}
          </div>
        ))}
      {hasLinks && (
        <div className="muted">
          {(data.uncoveredPaise ?? 0) > 100
            ? `${inr(data.uncoveredPaise)} of this payment is not covered by an imported statement yet, so it still counts as spend (an overpayment, or an older statement).`
            : 'Fully covered by the itemised card rows: not counted again as spend.'}
        </div>
      )}
      {!hasLinks && data.isCardBill && (
        <div className="muted">
          Card-bill payment, not linked to an imported statement{data.ignored ? ' (unlinked by hand)' : ''}: counted as spend until its statement is imported.
        </div>
      )}
      {!hasLinks &&
        data.candidates.map((c) => (
          <div key={c.statementId} className="row">
            <span>
              Looks like the payment for <b>{c.card}</b> statement {c.statementDate} ({inr(c.unpaidPaise)} unpaid)
            </span>
            <button onClick={() => call('card-link', json('PUT', { statementId: c.statementId, retype: true }))}>
              {data.isCardBill ? 'Link' : `Confirm and make it a card-bill payment (now typed ${data.txnType})`}
            </button>
          </div>
        ))}
      {manual}
      {hasLinks && (
        <button className="secondary" onClick={() => call('card-link', { method: 'DELETE' })}>
          Unlink
        </button>
      )}
      {data.ignored && (
        <button className="secondary" onClick={() => call('card-link/automatic', { method: 'POST' })}>
          Automatic
        </button>
      )}
      {err && <div className="error">{err}</div>}
    </div>
  )
}

/** On a savings debit: link it by hand to any imported card statement (any statement, including ones with nothing due). */
function ManualStatementPicker({ data, call }: { data: CardLinkInfo; call: (path: string, init: RequestInit) => Promise<void> }) {
  const confirm = useConfirm()
  const cards = useApi<CardSummary[]>('/cards')
  const [open, setOpen] = useState(false)
  const [sid, setSid] = useState('')
  const [amount, setAmount] = useState('')
  const [err, setErr] = useState<string | null>(null)
  const options = (cards.data ?? []).flatMap((c) => c.statements.map((s) => ({ ...s, card: c.name, last4: c.last4 })))
  if (options.length === 0) return null
  if (!open)
    return (
      <button className="secondary" onClick={() => setOpen(true)}>
        Link to a card statement…
      </button>
    )
  const submit = async () => {
    if (!sid) {
      setErr('Pick a statement')
      return
    }
    const r = amount.trim() ? Number(amount.replace(/,/g, '')) : null
    if (r !== null && (!isFinite(r) || r <= 0)) {
      setErr('Enter the amount in rupees, e.g. 12500 or 12,500.50')
      return
    }
    if (
      data.txnType !== 'cc_payment' &&
      !(await confirm(`This payment is typed "${data.txnType}". Linking makes it a card-bill payment and detaches it from any holding. Continue?`))
    )
      return
    setErr(null)
    call('card-link', json('PUT', { statementId: Number(sid), retype: true, ...(r !== null ? { amountPaise: Math.round(r * 100) } : {}) }))
  }
  return (
    <div className="row">
      <select value={sid} onChange={(e) => setSid(e.target.value)}>
        <option value="">Statement…</option>
        {options.map((s) => (
          <option key={s.statementId} value={s.statementId}>
            {s.card} {s.last4 ? `••${s.last4} ` : ''}· {s.statementDate} · {s.unpaidPaise > 100 ? `${inr(s.unpaidPaise)} unpaid` : 'nothing due'}
          </option>
        ))}
      </select>
      <input style={{ width: 120 }} placeholder="₹ (empty = auto)" value={amount} onChange={(e) => setAmount(e.target.value)} />
      <button onClick={submit}>Link</button>
      <button className="secondary" onClick={() => setOpen(false)}>
        Cancel
      </button>
      {err && <span className="error">{err}</span>}
    </div>
  )
}
