import { Fragment, useEffect, useState } from 'react'
import { api, inr, json, useApi, errMsg } from '../api'
import { useConfirm } from '../components'
import { activatable } from '../a11y'
import type {
  Account,
  Bill,
  BillCandidate,
  BillDetailData,
  BillDiscovery,
  BillFormInit,
  BillReceiver,
  BillReviewTxn,
  BillSchedule,
  BillsData,
  PayeeHit,
} from '../types'

/* Bills: who you pay regularly (receivers), what you owe them and how often (bills), and which transactions paid
   each period. Payments are matched automatically after every import; anything unclear waits in "Needs a decision". */

const FREQ: Record<string, string> = { monthly: 'Monthly', quarterly: 'Quarterly', half_yearly: 'Half-yearly', yearly: 'Yearly', irregular: 'Irregular' }
const STEP: Record<string, number> = { monthly: 1, quarterly: 3, half_yearly: 6, yearly: 12 }
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']
const HINT: Record<string, string> = { counterparty: 'Payee is', vpa: 'UPI id contains', text: 'Text contains' }
const REASON: Record<string, string> = {
  several_receivers: 'Matches more than one receiver',
  several_bills: 'Could be more than one of this receiver’s bills',
  amount_differs: 'Amount doesn’t match any bill (or any combination of them)',
}
const STATE: Record<string, { label: string; cls: string; help: string }> = {
  paid: { label: 'Paid', cls: 'st-paid', help: 'Payments linked for this period cover the bill' },
  partial: { label: 'Part paid', cls: 'st-partial', help: 'Some payment linked, less than the bill amount' },
  due: { label: 'Due', cls: 'st-due', help: 'Not paid yet; the due date has not passed' },
  overdue: { label: 'Overdue', cls: 'st-overdue', help: 'Due date passed and no payment found in your imported statements' },
  not_imported: { label: 'Not imported yet', cls: 'st-muted', help: 'Fell due after your newest imported statement; import it to check' },
  upcoming: { label: 'Upcoming', cls: 'st-upcoming', help: 'Next period' },
  irregular: { label: 'Irregular', cls: 'st-muted', help: 'No schedule: payments are just collected' },
  paused: { label: 'Paused', cls: 'st-muted', help: 'Not expecting payments for now' },
  closed: { label: 'Closed', cls: 'st-muted', help: 'No longer paid; history kept' },
}

const CSS = `
.bills .st { display:inline-block; padding:1px 8px; border-radius:10px; font-size:11px; white-space:nowrap; }
.bills .st-paid { background:#e6f5ea; color:#1b7a3a; } .bills .st-partial { background:#fff1d6; color:#8a5a00; }
.bills .st-due { background:#e0ecff; color:#1a47b8; } .bills .st-overdue { background:#fdecea; color:#b3261e; }
.bills .st-muted { background:#eef0f3; color:#6b7380; } .bills .st-upcoming { background:#f6f7f9; color:#6b7380; border:1px dashed #c9ced6; }
.bills .dots { display:flex; gap:3px; } .bills .dot { width:10px; height:10px; border-radius:3px; }
.bills .dot.st-paid { background:#5cb87a; } .bills .dot.st-partial { background:#e8b34a; } .bills .dot.st-due { background:#7aa2f0; }
.bills .dot.st-overdue { background:#e0736b; } .bills .dot.st-muted { background:#d5d9df; } .bills .dot.st-upcoming { background:#fff; border:1px dashed #c9ced6; }
.bills tr.open > td { background:#f5f8ff; } .bills tbody tr.click { cursor:pointer; } .bills tbody tr.click:hover > td { background:#fafbfc; }
.bills .grid { display:grid; grid-template-columns:repeat(auto-fill, minmax(130px, 1fr)); gap:6px; margin-bottom:12px; }
.bills .cell { border:1px solid #e3e6ea; border-radius:6px; padding:6px 8px; background:#fff; font-size:12px; }
.bills .cell b { display:block; font-size:13px; }
.bills .hint { display:inline-flex; gap:6px; align-items:center; background:#f1f3f6; border-radius:12px; padding:2px 4px 2px 10px; margin:0 6px 6px 0; font-size:12px; }
.bills .hint button { padding:0 6px; border:none; background:none; color:#6b7380; }
.bills .x { padding:2px 8px; font-size:12px; }
.bills fieldset { border:1px solid #e3e6ea; border-radius:8px; padding:10px 12px; margin:0 0 10px; }
.bills legend { font-size:12px; color:#555; padding:0 4px; }
`

const freqText = (b: BillSchedule) => {
  if (b.frequency === 'irregular') return 'Irregular'
  const day = b.dueDay ? ordinal(b.dueDay) : '1st'
  if (b.frequency === 'monthly') return `Monthly · ${day}`
  const step = STEP[b.frequency]
  return `${FREQ[b.frequency]} · ${day} ${dueMonths(step, b.anchorMonth ?? 1, b.dueMonthOffset ?? 0).join('/')}`
}
/** Month names a bill falls due in over a year, in calendar order. */
const dueMonths = (step: number, anchor: number, offset: number) =>
  Array.from({ length: 12 / step }, (_, i) => (anchor - 1 + offset + i * step) % 12)
    .sort((a, z) => a - z)
    .map((m) => MONTHS[m])
/** "Jan–Mar · Apr–Jun · Jul–Sep · Oct–Dec" for periods of `step` months starting in month `anchor`. */
const groupings = (step: number, anchor: number) =>
  Array.from({ length: 12 / step }, (_, i) => (anchor - 1 + i * step) % 12)
    .sort((a, z) => a - z)
    .map((m) => `${MONTHS[m]}–${MONTHS[(m + step - 1) % 12]}`)
    .join(' · ')
const ordinal = (n: number) => n + (n % 10 === 1 && n !== 11 ? 'st' : n % 10 === 2 && n !== 12 ? 'nd' : n % 10 === 3 && n !== 13 ? 'rd' : 'th')
const fmtDate = (d?: string | null) => (d ? new Date(d + 'T00:00:00').toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' }) : '—')
const daysFrom = (today: string, d: string) => Math.round((Date.parse(d) - Date.parse(today)) / 864e5)
const rupees = (paise?: number | null) => (paise == null ? '' : (paise / 100).toFixed(2).replace(/\.00$/, ''))

function State({ s }: { s: string }) {
  const x = STATE[s] ?? { label: s, cls: 'st-muted', help: '' }
  return (
    <span className={'st ' + x.cls} title={x.help}>
      {x.label}
    </span>
  )
}

/** Period options of a periodic bill around a date (for linking by hand). */
function periodOptions(b: BillSchedule, around: string, count = 8) {
  const step = STEP[b.frequency]
  if (!step) return []
  const d = new Date(around + 'T00:00:00')
  let idx = d.getFullYear() * 12 + d.getMonth()
  const anchor = (b.anchorMonth ?? 1) - 1
  idx -= (((idx - anchor) % step) + step) % step
  const out: { key: string; label: string }[] = []
  for (let i = -count / 2; i <= count / 2; i++) {
    const k = idx + i * step,
      y = Math.floor(k / 12),
      m = k % 12
    const end = k + step - 1
    const label = step === 1 ? `${MONTHS[m]} ${y}` : `${MONTHS[m]} ${y} – ${MONTHS[end % 12]} ${Math.floor(end / 12)}`
    out.push({ key: `${y}-${String(m + 1).padStart(2, '0')}`, label })
  }
  return out
}

export default function Bills() {
  const { data, error, reload } = useApi<BillsData>('/bills')
  const [err, setErr] = useState<string | null>(null)
  const [open, setOpen] = useState<number | null>(null)
  const [freq, setFreq] = useState('all')
  const [showClosed, setShowClosed] = useState(false)
  const [form, setForm] = useState<BillFormInit | null>(null) // new-bill form (prefill)
  const [showReview, setShowReview] = useState(false)
  const [showDiscover, setShowDiscover] = useState(false)
  const [busy, setBusy] = useState(false)

  const act = async (p: Promise<unknown>) => {
    try {
      await p
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const matchNow = () => {
    setBusy(true)
    act(api('/bills/match', { method: 'POST' })).finally(() => setBusy(false))
  }
  // GET /bills only reads; bring automatic matching up to date once when the page opens, then show the result
  useEffect(() => {
    api('/bills/match', { method: 'POST' })
      .then(reload)
      .catch(() => {})
  }, [reload])

  if (error) return <div className="error">{error}</div>
  if (!data) return <p className="muted">Loading bills…</p>
  const s = data.summary
  const bills: Bill[] = data.bills.filter((b) => (freq === 'all' || b.frequency === freq) && (showClosed || b.status !== 'closed'))
  const closedCount = data.bills.filter((b) => b.status === 'closed').length

  return (
    <div className="bills">
      <style>{CSS}</style>
      <div className="row" style={{ alignItems: 'center' }}>
        <h1 style={{ margin: 0, flex: 1 }}>Bills</h1>
        <button onClick={() => setForm({})}>+ New bill</button>
        <button className="secondary" onClick={() => setShowDiscover(!showDiscover)}>
          Find recurring payments
        </button>
        <button className="secondary" disabled={busy} onClick={matchNow} title="Payments are matched after every import and whenever this page opens">
          Match now
        </button>
      </div>
      <p className="muted" style={{ marginTop: 0 }}>
        Newest imported transaction: <b>{fmtDate(data.lastDataDate)}</b>. Payments in new statements are linked to their bills automatically when you import
        them.
      </p>
      {err && <div className="error">{err}</div>}

      <div className="totals">
        <div>
          Due this month<b>{inr(s.dueThisMonthPaise)}</b>
          <span className="muted">{inr(s.paidThisMonthPaise)} paid so far</span>
        </div>
        <div>
          Overdue<b className={s.overdueCount ? 'debit' : ''}>{s.overdueCount ? inr(s.overduePaise) : 'Nothing'}</b>
          <span className="muted">
            {s.overdueCount} period{s.overdueCount === 1 ? '' : 's'}
          </span>
        </div>
        <div>
          Next 30 days<b>{inr(s.upcoming30Paise)}</b>
          <span className="muted">still to pay</span>
        </div>
        <div>
          Bills<b>{data.bills.filter((b) => b.status === 'active').length} active</b>
          <span className="muted">
            {data.receivers.length} receiver{data.receivers.length === 1 ? '' : 's'}
          </span>
        </div>
      </div>

      {data.reviewCount > 0 && (
        <div className="card review-box on">
          <b>
            {data.reviewCount} payment{data.reviewCount === 1 ? '' : 's'} need{data.reviewCount === 1 ? 's' : ''} a decision
          </b>
          <span className="muted"> — they match one of your receivers, but which bill they pay isn’t clear.</span>{' '}
          <button className="secondary x" onClick={() => setShowReview(!showReview)}>
            {showReview ? 'Hide' : 'Review'}
          </button>
          {showReview && <Review onChange={reload} setErr={setErr} />}
        </div>
      )}

      {showDiscover && (
        <Discover
          onPick={(p) => {
            setForm(p)
            setShowDiscover(false)
          }}
        />
      )}
      {form && (
        <BillForm
          init={form}
          receivers={data.receivers}
          onCancel={() => setForm(null)}
          onSaved={(b) => {
            setForm(null)
            reload()
            setOpen(b.id)
          }}
        />
      )}

      <div className="row" style={{ marginTop: 14 }}>
        <div className="seg">
          {['all', 'monthly', 'quarterly', 'half_yearly', 'yearly', 'irregular'].map((f) => (
            <button key={f} className={freq === f ? '' : 'secondary'} onClick={() => setFreq(f)}>
              {f === 'all' ? 'All' : FREQ[f]}
            </button>
          ))}
        </div>
        {closedCount > 0 && (
          <label style={{ flexDirection: 'row', alignItems: 'center' }}>
            <input type="checkbox" checked={showClosed} onChange={(e) => setShowClosed(e.target.checked)} /> Show closed ({closedCount})
          </label>
        )}
      </div>

      {data.bills.length === 0 ? (
        <div className="card">
          <b>No bills yet.</b> Add one with <i>+ New bill</i>, or use <i>Find recurring payments</i> to start from payees you already pay every month.
          <div className="muted" style={{ marginTop: 6 }}>
            A bill belongs to a receiver (who you pay). A receiver can have several bills — e.g. two electricity meters — told apart by amount; one payment
            covering both is split between them.
          </div>
        </div>
      ) : (
        <table>
          <thead>
            <tr>
              <th>Bill</th>
              <th>Schedule</th>
              <th className="num">Amount</th>
              <th>Last paid</th>
              <th>Next due</th>
              <th>Status</th>
              <th>Recent periods</th>
            </tr>
          </thead>
          <tbody>
            {bills.map((b) => (
              <Fragment key={b.id}>
                <tr
                  className={'click' + (open === b.id ? ' open' : '') + (b.status !== 'active' ? ' dim' : '')}
                  {...activatable(() => setOpen(open === b.id ? null : b.id), open === b.id)}
                >
                  <td>
                    <b>{b.name}</b>
                    <div className="muted">{b.receiverName}</div>
                  </td>
                  <td>{freqText(b)}</td>
                  <td className="num">{b.expectedPaise != null ? inr(b.expectedPaise) : <span className="muted">varies</span>}</td>
                  <td>
                    {b.lastPaid ? (
                      <>
                        {fmtDate(b.lastPaid.date)}
                        <div className="muted">{inr(b.lastPaid.amountPaise)}</div>
                      </>
                    ) : (
                      <span className="muted">—</span>
                    )}
                  </td>
                  <td>
                    {b.nextDue ? (
                      <>
                        {fmtDate(b.nextDue.dueDate)}
                        {b.nextDue.estimated ? <div className="muted">estimate</div> : <div className="muted">{dueIn(data.today, b.nextDue.dueDate)}</div>}
                      </>
                    ) : (
                      <span className="muted">—</span>
                    )}
                  </td>
                  <td>
                    <State s={b.state} />
                    {b.missed && b.missed.length > 0 && <div className="muted">{b.missed.join(', ')}</div>}
                  </td>
                  <td>
                    {b.periods ? (
                      <div className="dots">
                        {[...b.periods]
                          .slice(0, 7)
                          .reverse()
                          .map((p) => (
                            <span
                              key={p.period}
                              className={'dot ' + (STATE[p.state]?.cls ?? 'st-muted')}
                              title={`${p.label}: ${STATE[p.state]?.label ?? p.state}${p.paidPaise ? ' · ' + inr(p.paidPaise) : ''}`}
                            />
                          ))}
                      </div>
                    ) : (
                      <span className="muted">
                        {b.paymentsCount} payment{b.paymentsCount === 1 ? '' : 's'}
                        {b.typicalGapDays ? ` · every ~${b.typicalGapDays} days` : ''}
                      </span>
                    )}
                  </td>
                </tr>
                {open === b.id && (
                  <tr>
                    <td colSpan={7}>
                      <BillDetail
                        id={b.id}
                        receivers={data.receivers}
                        onChange={reload}
                        onDeleted={() => {
                          setOpen(null)
                          reload()
                        }}
                      />
                    </td>
                  </tr>
                )}
              </Fragment>
            ))}
            {bills.length === 0 && (
              <tr>
                <td colSpan={7} className="muted">
                  No bills with this filter.
                </td>
              </tr>
            )}
          </tbody>
        </table>
      )}
    </div>
  )
}

function dueIn(today: string, d: string) {
  const n = daysFrom(today, d)
  return n === 0 ? 'today' : n > 0 ? `in ${n} day${n === 1 ? '' : 's'}` : `${-n} day${n === -1 ? '' : 's'} ago`
}

// ------------------------------------------------------------------ one bill

function BillDetail({ id, receivers, onChange, onDeleted }: { id: number; receivers: BillReceiver[]; onChange: () => void; onDeleted: () => void }) {
  const confirm = useConfirm()
  const { data: b, error, reload } = useApi<BillDetailData>('/bills/' + id)
  const [err, setErr] = useState<string | null>(null)
  const [editing, setEditing] = useState(false)
  const [byId, setById] = useState('')
  const [showAll, setShowAll] = useState(false)
  const act = async (p: Promise<unknown>) => {
    try {
      await p
      setErr(null)
      reload()
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  if (error) return <div className="error">{error}</div>
  if (!b) return <p className="muted">Loading…</p>
  const elsewhere = b.candidates.filter((c) => c.linkedTo.length > 0)
  const shown = b.candidates.filter((c) => showAll || c.linkedTo.length === 0)
  const link = (txnId: number | string, body: Record<string, unknown> = {}) =>
    act(api(`/bills/${id}/payments/${String(txnId).replace('#', '').trim()}`, json('PUT', body)))
  const unlink = (txnId: number) => act(api(`/bills/${id}/payments/${txnId}`, { method: 'DELETE' }))
  const automatic = (txnId: number) => act(api(`/bill-txns/${txnId}/automatic`, { method: 'POST' }))
  const remove = async () => {
    if (!(await confirm(`Delete the bill “${b.name}”? Its links go too; the transactions themselves are not changed.`, 'Delete'))) return
    try {
      await api('/bills/' + id, { method: 'DELETE' })
      onDeleted()
    } catch (e) {
      setErr(errMsg(e))
    }
  }

  return (
    <div className="card" style={{ margin: 6 }}>
      {err && <div className="error">{err}</div>}
      <div className="row" style={{ alignItems: 'center' }}>
        <div style={{ flex: 1 }}>
          <b>{b.name}</b> · {freqText(b)} ·{' '}
          {b.expectedPaise != null ? (
            <>
              {inr(b.expectedPaise)} <span className="muted">(±{b.tolerancePct}%)</span>
            </>
          ) : (
            'amount varies'
          )}
          {b.payFromAccount && <span className="muted"> · usually from {b.payFromAccount}</span>}
          {b.startsOn && <span className="muted"> · since {fmtDate(b.startsOn)}</span>}
          {b.notes && <div className="muted">{b.notes}</div>}
        </div>
        <button className="secondary" onClick={() => setEditing(!editing)}>
          {editing ? 'Close' : 'Edit'}
        </button>
        <button className="secondary" onClick={remove}>
          Delete
        </button>
      </div>
      {editing && (
        <BillForm
          init={b}
          receivers={receivers}
          onCancel={() => setEditing(false)}
          onSaved={() => {
            setEditing(false)
            reload()
            onChange()
          }}
        />
      )}

      {b.receiver && (
        <ReceiverHints
          r={b.receiver}
          onChange={() => {
            reload()
            onChange()
          }}
          setErr={setErr}
        />
      )}

      {b.periods.length > 0 && (
        <>
          <h2>Periods</h2>
          <div className="grid">
            {b.periods.map((p) => (
              <div key={p.period} className="cell">
                <b>{p.label}</b>
                <span className="muted">due {fmtDate(p.dueDate)}</span>
                <div style={{ marginTop: 4 }}>
                  <State s={p.state} /> {(p.paidPaise ?? 0) > 0 && <span className="muted">{inr(p.paidPaise)}</span>}
                </div>
              </div>
            ))}
          </div>
        </>
      )}

      <h2>Payments</h2>
      {b.payments.length === 0 ? (
        <p className="muted">No payments linked yet.</p>
      ) : (
        <table>
          <thead>
            <tr>
              <th>Date</th>
              <th>Paid to</th>
              <th>Account</th>
              <th>Period</th>
              <th className="num">Counts</th>
              <th>Linked</th>
              <th>
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {b.payments.map((p) => (
              <tr key={p.txnId}>
                <td>
                  {fmtDate(p.txnDate)}
                  <div className="muted">#{p.txnId}</div>
                </td>
                <td>
                  {p.payee}
                  {p.description && p.description !== p.payee && <div className="muted">{p.description}</div>}
                </td>
                <td>{p.account}</td>
                <td>{p.period ? periodLabel(b, p.period) : '—'}</td>
                <td className="num">
                  {inr(p.amountPaise)}
                  {p.amountPaise !== p.txnAmountPaise && (
                    <div className="muted">
                      of {inr(p.txnAmountPaise)}
                      {p.sharedWith ? ' (split)' : ''}
                    </div>
                  )}
                </td>
                <td>{p.method === 'auto' ? <span className="muted">automatically</span> : <span className="badge">by hand</span>}</td>
                <td style={{ whiteSpace: 'nowrap' }}>
                  <button className="secondary x" onClick={() => unlink(p.txnId)} title="Not a payment of this bill; automatic matching will leave it alone">
                    Unlink
                  </button>{' '}
                  {p.method === 'manual' && (
                    <button className="secondary x" onClick={() => automatic(p.txnId)} title="Drop the hand-made link and let automatic matching decide">
                      Automatic
                    </button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <h2>Other payments to {b.receiverName}</h2>
      {shown.length === 0 ? (
        <p className="muted">
          None{elsewhere.length ? ' that is not linked to another bill' : ''} — every payment that matches this receiver is linked. Add a way to recognise more
          payments above, or link one by ID.
        </p>
      ) : (
        <table>
          <thead>
            <tr>
              <th>Date</th>
              <th>Paid to</th>
              <th>Account</th>
              <th className="num">Amount</th>
              <th>Now</th>
              <th>Link to this bill</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((c) => (
              <Candidate key={c.id} bill={b} c={c} link={link} automatic={automatic} />
            ))}
          </tbody>
        </table>
      )}
      {elsewhere.length > 0 && (
        <button className="secondary x" style={{ marginTop: 6 }} onClick={() => setShowAll(!showAll)}>
          {showAll ? 'Hide' : 'Show'} {elsewhere.length} linked to {(b.receiver?.billCount ?? 0) > 2 ? 'its other bills' : 'its other bill'}
        </button>
      )}
      <div className="row" style={{ marginTop: 10 }}>
        <label>
          Link a transaction by ID
          <input value={byId} placeholder="#1234" onChange={(e) => setById(e.target.value)} style={{ width: 110 }} />
        </label>
        <button
          className="secondary"
          disabled={!byId.trim()}
          onClick={() => {
            link(byId)
            setById('')
          }}
        >
          Link
        </button>
        <span className="muted">The ID is shown on the Transactions page. It is linked to the period it most likely pays.</span>
      </div>
    </div>
  )
}

function periodLabel(b: BillSchedule, period: string) {
  return periodOptions(b, period + '-01', 0)[0]?.label ?? period
}

function Candidate({
  bill,
  c,
  link,
  automatic,
}: {
  bill: BillSchedule
  c: BillCandidate
  link: (id: number, body?: Record<string, unknown>) => void
  automatic: (id: number) => void
}) {
  const [period, setPeriod] = useState<string>(c.suggestedPeriod ?? '')
  const [amount, setAmount] = useState('')
  const opts = bill.frequency === 'irregular' ? [] : periodOptions(bill, c.txnDate)
  return (
    <tr>
      <td>
        {fmtDate(c.txnDate)}
        <div className="muted">#{c.id}</div>
      </td>
      <td>{c.payee}</td>
      <td>{c.account}</td>
      <td className="num">{inr(c.amountPaise)}</td>
      <td>
        {c.linkedTo.length > 0 ? (
          c.linkedTo.map((l) => (
            <div key={l.billId}>
              {l.billName} <span className="muted">{inr(l.amountPaise)}</span>
            </div>
          ))
        ) : c.ignored ? (
          <>
            <span className="muted">unlinked</span>{' '}
            <button className="secondary x" onClick={() => automatic(c.id)}>
              Automatic
            </button>
          </>
        ) : (
          <span className="muted">—</span>
        )}
      </td>
      <td>
        <div className="row" style={{ marginBottom: 0, alignItems: 'center' }}>
          {opts.length > 0 && (
            <select value={period} onChange={(e) => setPeriod(e.target.value)}>
              {opts.map((o) => (
                <option key={o.key} value={o.key}>
                  {o.label}
                  {o.key === c.suggestedPeriod ? ' (suggested)' : ''}
                </option>
              ))}
            </select>
          )}
          <input
            value={amount}
            onChange={(e) => setAmount(e.target.value)}
            placeholder="all"
            title="Part of the payment that is for this bill (leave empty for all of what is not linked elsewhere)"
            style={{ width: 80 }}
          />
          <button className="x" onClick={() => link(c.id, { ...(period ? { period } : {}), ...(amount.trim() ? { amount: amount.trim() } : {}) })}>
            Link
          </button>
        </div>
      </td>
    </tr>
  )
}

// ------------------------------------------------------------------ receiver hints

function ReceiverHints({ r, onChange, setErr }: { r: BillReceiver; onChange: () => void; setErr: (s: string | null) => void }) {
  const [kind, setKind] = useState('text')
  const [value, setValue] = useState('')
  const [name, setName] = useState(r.name)
  const act = async (p: Promise<unknown>) => {
    try {
      await p
      setErr(null)
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const add = (k: string, v: string) => act(api(`/bill-receivers/${r.id}/hints`, json('POST', { kind: k, value: v }))).then(() => setValue(''))
  return (
    <fieldset style={{ marginTop: 10 }}>
      <legend>Receiver</legend>
      <div className="row" style={{ alignItems: 'center' }}>
        <input value={name} onChange={(e) => setName(e.target.value)} style={{ width: 220 }} />
        {name.trim() !== r.name && (
          <button className="secondary x" onClick={() => act(api('/bill-receivers/' + r.id, json('PATCH', { name })))}>
            Rename
          </button>
        )}
        <span className="muted">
          {r.billCount} bill{r.billCount === 1 ? '' : 's'}
        </span>
      </div>
      <div className="muted" style={{ marginBottom: 6 }}>
        A payment is this receiver’s when any of these match:
      </div>
      <div>
        {r.hints.map((h) => (
          <span key={h.id} className="hint">
            {HINT[h.kind]} <b>{h.kind === 'counterparty' ? (h.label ?? '#' + h.value) : h.value}</b>
            <button title="Remove" onClick={() => act(api('/bill-hints/' + h.id, { method: 'DELETE' }))}>
              ×
            </button>
          </span>
        ))}
        {r.hints.length === 0 && <span className="muted">Nothing yet — no payment will be matched automatically.</span>}
      </div>
      <div className="row" style={{ marginTop: 6, marginBottom: 0 }}>
        <select
          value={kind}
          onChange={(e) => {
            setKind(e.target.value)
            setValue('')
          }}
        >
          {Object.keys(HINT).map((k) => (
            <option key={k} value={k}>
              {HINT[k]}
            </option>
          ))}
        </select>
        {kind === 'counterparty' ? (
          <PayeePicker onPick={(id) => add('counterparty', String(id))} />
        ) : (
          <>
            <input value={value} onChange={(e) => setValue(e.target.value)} placeholder={kind === 'vpa' ? 'e.g. tatapower' : 'e.g. BESCOM'} />
            <button className="secondary" disabled={value.trim().length < 3} onClick={() => add(kind, value)}>
              Add
            </button>
          </>
        )}
      </div>
    </fieldset>
  )
}

/** Search the payee names your imported debits carry. */
function PayeePicker({ onPick }: { onPick: (id: number, name: string) => void }) {
  const [q, setQ] = useState('')
  const [res, setRes] = useState<PayeeHit[] | null>(null)
  useEffect(() => {
    const t = setTimeout(() => {
      api<PayeeHit[]>('/bill-receivers/counterparties?q=' + encodeURIComponent(q))
        .then(setRes)
        .catch(() => setRes([]))
    }, 200)
    return () => clearTimeout(t)
  }, [q])
  return (
    <div>
      <input value={q} onChange={(e) => setQ(e.target.value)} placeholder="Search payees…" />
      {res && (
        <div style={{ maxHeight: 160, overflow: 'auto', border: '1px solid #e3e6ea', borderRadius: 6, marginTop: 4, background: '#fff' }}>
          {res.length === 0 && (
            <div className="muted" style={{ padding: 6 }}>
              No payee with that name in your debits.
            </div>
          )}
          {res.map((p) => (
            <div key={p.id} style={{ padding: '4px 8px', cursor: 'pointer' }} {...activatable(() => onPick(p.id, p.name), undefined, true)}>
              {p.name}{' '}
              <span className="muted">
                {p.payments} payment{p.payments === 1 ? '' : 's'}, last {fmtDate(p.lastDate)}
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  )
}

// ------------------------------------------------------------------ create / edit

interface BillFormState {
  receiverId: string
  receiverName: string
  hintKind: string
  hintValue: string
  hintLabel: string
  name: string
  frequency: string
  dueDay: number | string
  anchorMonth: number | string
  dueMonthOffset: number | string
  expectedAmount: string
  tolerancePct: number | string
  payFromAccountId: number | string
  startsOn: string
  status: string
  notes: string
}

function BillForm({
  init,
  receivers,
  onCancel,
  onSaved,
}: {
  init: BillFormInit
  receivers: BillReceiver[]
  onCancel: () => void
  onSaved: (b: { id: number }) => void
}) {
  const editing = !!init.id
  const [f, setF] = useState<BillFormState>(() => ({
    receiverId: init.receiverId != null ? String(init.receiverId) : '', // new bill: a new receiver unless one is picked
    receiverName: init.receiverName ?? '',
    hintKind: init.hintKind ?? 'text',
    hintValue: init.hintValue ?? '',
    hintLabel: init.hintLabel ?? '',
    name: init.name ?? '',
    frequency: init.frequency ?? 'monthly',
    dueDay: init.dueDay ?? 1,
    anchorMonth: init.anchorMonth ?? 1, // calendar quarters / halves by default
    dueMonthOffset: init.dueMonthOffset ?? 0,
    expectedAmount: init.expectedPaise != null ? rupees(init.expectedPaise) : (init.expectedAmount ?? ''),
    tolerancePct: init.tolerancePct ?? 10,
    payFromAccountId: init.payFromAccountId ?? '',
    startsOn: init.startsOn ?? '',
    status: init.status ?? 'active',
    notes: init.notes ?? '',
  }))
  const accounts = useApi<Account[]>('/accounts')
  const [err, setErr] = useState<string | null>(null)
  const set = <K extends keyof BillFormState>(k: K, v: BillFormState[K]) => setF((x) => ({ ...x, [k]: v }))
  const newReceiver = !editing && f.receiverId === ''
  const periodic = f.frequency !== 'irregular'

  const save = async () => {
    const body: Record<string, unknown> = {
      name: f.name,
      frequency: f.frequency,
      dueDay: periodic ? f.dueDay : null,
      anchorMonth: periodic && f.frequency !== 'monthly' ? f.anchorMonth : null,
      dueMonthOffset: f.frequency === 'quarterly' || f.frequency === 'half_yearly' ? Number(f.dueMonthOffset) % STEP[f.frequency] : 0,
      expectedAmount: f.expectedAmount,
      tolerancePct: f.tolerancePct,
      payFromAccountId: f.payFromAccountId || null,
      startsOn: f.startsOn || null,
      status: f.status,
      notes: f.notes,
    }
    if (newReceiver) {
      body.receiverName = f.receiverName
      if (f.hintValue.toString().trim()) body.hints = [{ kind: f.hintKind, value: String(f.hintValue).trim() }]
    } else body.receiverId = f.receiverId
    try {
      const b = editing ? await api<{ id: number }>('/bills/' + init.id, json('PATCH', body)) : await api<{ id: number }>('/bills', json('POST', body))
      onSaved(b)
    } catch (e) {
      setErr(errMsg(e))
    }
  }

  return (
    <div className="card" style={{ marginTop: 10 }}>
      <b>{editing ? 'Edit bill' : 'New bill'}</b>
      {err && (
        <div className="error" style={{ marginTop: 8 }}>
          {err}
        </div>
      )}
      <fieldset style={{ marginTop: 8 }}>
        <legend>Who you pay</legend>
        <div className="row" style={{ marginBottom: 0 }}>
          <label>
            Receiver
            <select value={f.receiverId} onChange={(e) => set('receiverId', e.target.value)}>
              {!editing && <option value="">+ New receiver…</option>}
              {receivers.map((r) => (
                <option key={r.id} value={r.id}>
                  {r.name}
                </option>
              ))}
            </select>
          </label>
          {newReceiver && (
            <>
              <label>
                Name
                <input value={f.receiverName} onChange={(e) => set('receiverName', e.target.value)} placeholder="e.g. Tata Power" />
              </label>
              <label>
                Recognise payments by
                <select
                  value={f.hintKind}
                  onChange={(e) => {
                    set('hintKind', e.target.value)
                    set('hintValue', '')
                    set('hintLabel', '')
                  }}
                >
                  {Object.keys(HINT).map((k) => (
                    <option key={k} value={k}>
                      {HINT[k]}
                    </option>
                  ))}
                </select>
              </label>
              {f.hintKind === 'counterparty' ? (
                <label>
                  Payee
                  {f.hintValue ? (
                    <span style={{ padding: '6px 0' }}>
                      <b>{f.hintLabel}</b>{' '}
                      <button className="secondary x" onClick={() => set('hintValue', '')}>
                        change
                      </button>
                    </span>
                  ) : (
                    <PayeePicker
                      onPick={(id, name) => {
                        set('hintValue', String(id))
                        set('hintLabel', name)
                        if (!f.receiverName) set('receiverName', name)
                      }}
                    />
                  )}
                </label>
              ) : (
                <label>
                  Text
                  <input
                    value={f.hintValue}
                    onChange={(e) => set('hintValue', e.target.value)}
                    placeholder={f.hintKind === 'vpa' ? 'e.g. tatapower' : 'e.g. TATA POWER'}
                  />
                </label>
              )}
            </>
          )}
        </div>
        {newReceiver && (
          <div className="muted" style={{ marginTop: 6 }}>
            You can add more ways to recognise this receiver’s payments later (e.g. its name on your other bank).
          </div>
        )}
      </fieldset>
      <fieldset>
        <legend>The bill</legend>
        <div className="row" style={{ marginBottom: 0 }}>
          <label>
            Bill name
            <input value={f.name} onChange={(e) => set('name', e.target.value)} placeholder="e.g. Home meter" />
          </label>
          <label>
            How often
            <select value={f.frequency} onChange={(e) => set('frequency', e.target.value)}>
              {Object.keys(FREQ).map((k) => (
                <option key={k} value={k}>
                  {FREQ[k]}
                </option>
              ))}
            </select>
          </label>
          {periodic && (
            <label>
              Due on day
              <input type="number" min={1} max={31} value={f.dueDay} onChange={(e) => set('dueDay', e.target.value)} style={{ width: 70 }} />
            </label>
          )}
          {f.frequency === 'yearly' && (
            <label>
              Due in
              <select value={f.anchorMonth} onChange={(e) => set('anchorMonth', Number(e.target.value))}>
                {MONTHS.map((m, i) => (
                  <option key={m} value={i + 1}>
                    {m}
                  </option>
                ))}
              </select>
            </label>
          )}
          {(f.frequency === 'quarterly' || f.frequency === 'half_yearly') &&
            (() => {
              const step = STEP[f.frequency]
              const anchor = ((Number(f.anchorMonth) - 1) % step) + 1
              const offset = Number(f.dueMonthOffset) < step ? Number(f.dueMonthOffset) : 0
              return (
                <>
                  <label>
                    {f.frequency === 'quarterly' ? 'Quarters' : 'Half-years'}
                    <select value={anchor} onChange={(e) => set('anchorMonth', Number(e.target.value))}>
                      {Array.from({ length: step }, (_, i) => (
                        <option key={i} value={i + 1}>
                          {groupings(step, i + 1)}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label>
                    Falls due in
                    <select value={offset} onChange={(e) => set('dueMonthOffset', Number(e.target.value))}>
                      {Array.from({ length: step }, (_, i) => (
                        <option key={i} value={i}>
                          {dueMonths(step, anchor, i).join(', ')} ({ordinal(i + 1)} month)
                        </option>
                      ))}
                    </select>
                  </label>
                </>
              )
            })()}
          <label>
            Amount (₹)
            <input value={f.expectedAmount} onChange={(e) => set('expectedAmount', e.target.value)} placeholder="empty = varies" style={{ width: 110 }} />
          </label>
          {String(f.expectedAmount).trim() !== '' && (
            <label>
              ± %<input type="number" min={0} max={100} value={f.tolerancePct} onChange={(e) => set('tolerancePct', e.target.value)} style={{ width: 60 }} />
            </label>
          )}
        </div>
        <div className="row" style={{ marginTop: 10, marginBottom: 0 }}>
          <label>
            Usually paid from
            <select value={f.payFromAccountId ?? ''} onChange={(e) => set('payFromAccountId', e.target.value)}>
              <option value="">Any account</option>
              {(accounts.data ?? []).map((a) => (
                <option key={a.id} value={a.id}>
                  {a.displayName}
                </option>
              ))}
            </select>
          </label>
          <label>
            Started on
            <input type="date" value={f.startsOn ?? ''} onChange={(e) => set('startsOn', e.target.value)} />
          </label>
          {editing && (
            <label>
              Status
              <select value={f.status} onChange={(e) => set('status', e.target.value)}>
                <option value="active">Active</option>
                <option value="paused">Paused</option>
                <option value="closed">Closed</option>
              </select>
            </label>
          )}
          <label style={{ flex: 1 }}>
            Notes
            <input value={f.notes ?? ''} onChange={(e) => set('notes', e.target.value)} />
          </label>
        </div>
        <div className="muted" style={{ marginTop: 8 }}>
          With an amount, payments within ± that % count as this bill — that is how two bills of one receiver are told apart, and a payment of both together is
          split.
          {periodic &&
            ' A payment up to ' +
              (f.frequency === 'monthly' ? '10' : f.frequency === 'quarterly' ? '30' : '45') +
              ' days before the due date counts for that period. A late payment counts for the period it falls in, unless that one is already paid — then for the unpaid one before it.'}
        </div>
      </fieldset>
      <div className="row" style={{ marginBottom: 0 }}>
        <button onClick={save}>{editing ? 'Save' : 'Create bill'}</button>
        <button className="secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </div>
  )
}

// ------------------------------------------------------------------ review & discovery

function Review({ onChange, setErr }: { onChange: () => void; setErr: (s: string | null) => void }) {
  const { data, reload } = useApi<BillReviewTxn[]>('/bills/review')
  const act = async (p: Promise<unknown>) => {
    try {
      await p
      setErr(null)
      reload()
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  if (!data) return <p className="muted">Loading…</p>
  if (data.length === 0) return <p className="muted">Nothing left to decide.</p>
  return (
    <table style={{ marginTop: 10 }}>
      <thead>
        <tr>
          <th>Date</th>
          <th>Paid to</th>
          <th className="num">Amount</th>
          <th>Why</th>
          <th>It pays…</th>
        </tr>
      </thead>
      <tbody>
        {data.map((t) => (
          <tr key={t.id}>
            <td>
              {fmtDate(t.txnDate)}
              <div className="muted">
                #{t.id} · {t.account}
              </div>
            </td>
            <td>
              {t.payee}
              <div className="muted">{t.receivers.map((r) => r.name).join(', ')}</div>
            </td>
            <td className="num">{inr(t.amountPaise)}</td>
            <td className="muted">{REASON[t.reason] ?? t.reason}</td>
            <td>
              {t.options.map((o) => (
                <button
                  key={o.id}
                  className="secondary x"
                  style={{ margin: '0 4px 4px 0' }}
                  onClick={() => act(api(`/bills/${o.id}/payments/${t.id}`, json('PUT', o.suggestedPeriod ? { period: o.suggestedPeriod } : {})))}
                >
                  {o.name}
                  {o.expectedPaise != null ? ` (${inr(o.expectedPaise)})` : ''}
                </button>
              ))}
              <button className="secondary x" onClick={() => act(api(`/bill-txns/${t.id}/ignore`, { method: 'POST' }))}>
                Not a bill
              </button>
              {t.options.length > 1 && <div className="muted">To split it, open a bill and link it with an amount.</div>}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

function Discover({ onPick }: { onPick: (prefill: BillFormInit) => void }) {
  const { data, error } = useApi<BillDiscovery[]>('/bills/discover')
  return (
    <div className="card">
      <b>Recurring payments that aren’t bills yet</b>
      <span className="muted"> — payees you paid in at least 3 different months of the last 18.</span>
      {error && <div className="error">{error}</div>}
      {!data ? (
        <p className="muted">Looking…</p>
      ) : data.length === 0 ? (
        <p className="muted">Nothing found: every regular payee is already a bill receiver.</p>
      ) : (
        <table style={{ marginTop: 8 }}>
          <thead>
            <tr>
              <th>Payee</th>
              <th>Seen</th>
              <th>Looks</th>
              <th className="num">Typical amount</th>
              <th>Last paid</th>
              <th>
                <span className="sr-only">Actions</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {data.map((d, i) => (
              <tr key={i}>
                <td>{d.name}</td>
                <td>
                  {d.payments} payments in {d.months} months
                </td>
                <td>
                  {FREQ[d.frequency]}
                  {d.frequency !== 'irregular' && <span className="muted"> · around the {ordinal(d.dueDay ?? 1)}</span>}
                </td>
                <td className="num">
                  {inr(d.typicalPaise)}
                  {!d.steadyAmount && <div className="muted">varies</div>}
                </td>
                <td>{fmtDate(d.lastDate)}</td>
                <td>
                  <button
                    className="secondary x"
                    onClick={() =>
                      onPick({
                        receiverName: d.name ?? undefined,
                        name: d.name ?? undefined,
                        frequency: d.frequency ?? undefined,
                        dueDay: d.dueDay ?? undefined,
                        anchorMonth: d.anchorMonth ?? undefined,
                        dueMonthOffset: d.dueMonthOffset ?? undefined,
                        expectedAmount: d.steadyAmount ? rupees(d.typicalPaise) : '',
                        hintKind: d.counterpartyId ? 'counterparty' : 'text',
                        hintValue: d.counterpartyId ? String(d.counterpartyId) : (d.name ?? undefined),
                        hintLabel: d.name ?? undefined,
                      })
                    }
                  >
                    Make it a bill
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  )
}
