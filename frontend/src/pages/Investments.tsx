import { Fragment, useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { BulkLink } from './Transactions'
import PpfPanel from './PpfPanel'
import Redemptions from './Redemptions'
import { api, inr, json, useApi, uuid, errMsg } from '../api'
import { activatable } from '../a11y'
import type { CellRow, InvestmentDetail, InvestmentRow, NumericField, TransactionList, TxnRow } from '../types'

const KINDS = ['fd', 'rd', 'ppf', 'ssa', 'stocks', 'mutual_fund', 'nps', 'broker_cash', 'family', 'other']
const LABEL: Record<string, string> = {
  fd: 'Fixed deposits',
  rd: 'Recurring deposits',
  ppf: 'PPF',
  ssa: 'SSA',
  stocks: 'Shares',
  mutual_fund: 'Mutual funds',
  nps: 'NPS',
  broker_cash: 'Broker',
  family: 'Family',
  other: 'Other',
}

const ymd = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`

/** Indian financial year: 1 Apr .. 31 Mar. `startYear` is the calendar year it begins in. */
const fy = (startYear: number) => ({ from: `${startYear}-04-01`, to: `${startYear + 1}-03-31` })
const fyLabel = (startYear: number) => `FY ${startYear}-${String((startYear + 1) % 100).padStart(2, '0')}`

function presets(now = new Date()) {
  const y = now.getFullYear(),
    m = now.getMonth()
  const fyStart = m >= 3 ? y : y - 1
  const qStartMonth = Math.floor(m / 3) * 3
  const ago = (days: number) => {
    const d = new Date(now)
    d.setDate(d.getDate() - days)
    return ymd(d)
  }
  return [
    { label: 'All time', from: '', to: '' },
    { label: `This FY (${fyLabel(fyStart)})`, ...fy(fyStart) },
    { label: `Last FY (${fyLabel(fyStart - 1)})`, ...fy(fyStart - 1) },
    { label: `${fyLabel(fyStart - 2)}`, ...fy(fyStart - 2) },
    { label: 'This quarter', from: ymd(new Date(y, qStartMonth, 1)), to: ymd(new Date(y, qStartMonth + 3, 0)) },
    { label: 'This month', from: ymd(new Date(y, m, 1)), to: ymd(new Date(y, m + 1, 0)) },
    { label: 'Last 30 days', from: ago(30), to: ymd(now) },
    { label: 'Last 90 days', from: ago(90), to: ymd(now) },
    { label: 'Last 12 months', from: ago(365), to: ymd(now) },
  ]
}

/** FD maturity value with quarterly compounding: P x (1 + r/4)^(4t), t = days between start and maturity / 365. Null until all inputs exist. */
export function fdInputs(h: Pick<InvestmentRow, 'principalPaise' | 'investedPaise' | 'startDate' | 'openedOn'>) {
  return { principal: h.principalPaise ?? h.investedPaise ?? 0, start: h.startDate ?? h.openedOn ?? null }
}
export function fdMaturityPaise(
  h: Pick<InvestmentRow, 'principalPaise' | 'investedPaise' | 'startDate' | 'openedOn' | 'kind' | 'interestRateBps' | 'maturityDate'>,
): number | null {
  const { principal, start } = fdInputs(h)
  if (h.kind !== 'fd' || h.interestRateBps == null || !h.maturityDate || !start || !(principal > 0)) return null
  const days = (Date.parse(h.maturityDate) - Date.parse(String(start).slice(0, 10))) / 86400000
  if (!(days > 0)) return null
  return Math.round(principal * Math.pow(1 + h.interestRateBps / 10000 / 4, 4 * (days / 365)))
}

export default function Investments() {
  const [range, setRange] = useState({ from: '', to: '' })
  const ranged = !!(range.from || range.to)
  const qs = new URLSearchParams()
  if (range.from) qs.set('from', range.from)
  if (range.to) qs.set('to', range.to)
  const { data: all, error, reload } = useApi<InvestmentRow[]>('/investments' + (ranged ? '?' + qs : ''))
  // with a date filter on, only show holdings that had any activity (or an opening balance) in that range
  const data = all && ranged ? all.filter((h) => h.investedPaise || h.redeemedPaise || h.returnsPaise) : all
  const unlinked = useApi<{ total: number }>('/transactions?unlinkedInvestment=1&limit=1')
  const [sel, setSel] = useState<InvestmentDetail | null>(null)
  const [adding, setAdding] = useState(false)
  const [err, setErr] = useState<string | null>(null)
  // money sent to family is tracked here but is not an investment: keep it out of the investment totals
  const sum = (k: NumericField<InvestmentRow>) => (data ?? []).filter((h) => h.kind !== 'family').reduce((a, h) => a + (h[k] ?? 0), 0)
  const family = (data ?? []).filter((h) => h.kind === 'family').reduce((a, h) => a + (h.investedPaise ?? 0) - (h.redeemedPaise ?? 0), 0)
  const open = async (id: number) => setSel(await api<InvestmentDetail>('/investments/' + id + (ranged ? '?' + qs : '')))
  useEffect(() => {
    if (sel) open(sel.id)
  }, [range.from, range.to]) // eslint-disable-line react-hooks/exhaustive-deps
  // fully redeemed holdings are listed on their own, out of the current investments
  const active = data?.filter((h) => !h.fullyRedeemed) ?? []
  const redeemed = data?.filter((h) => h.fullyRedeemed) ?? []
  const groups = KINDS.filter((k) => active.some((h) => h.kind === k))
  const unpaired = data?.filter((h) => (h.unpairedCount ?? 0) > 0) ?? []
  const unpairedTotal = unpaired.reduce((a, h) => a + (h.unpairedCount ?? 0), 0)
  // drill-down: clicking an amount shows the transactions behind it (same as the money-flow page)
  const [cell, setCell] = useState<{ id: number; kind: string } | null>(null)
  const [cellRows, setCellRows] = useState<CellRow[] | null>(null)
  const [cellErr, setCellErr] = useState<string | null>(null)
  const loadCell = (id: number, kind: string) => {
    setCellRows(null)
    setCellErr(null)
    api<CellRow[]>(`/investments/${id}/cell/${kind}` + (ranged ? '?' + qs : ''))
      .then(setCellRows)
      .catch((e) => setCellErr(e.message))
  }
  const toggleCell = (id: number, kind: string) => {
    if (cell?.id === id && cell.kind === kind) {
      setCell(null)
      return
    }
    setCell({ id, kind })
    loadCell(id, kind)
  }
  useEffect(() => {
    if (cell) loadCell(cell.id, cell.kind)
  }, [range.from, range.to]) // eslint-disable-line react-hooks/exhaustive-deps

  const table = (rows: InvestmentRow[], isFd: boolean, showNet: boolean) => {
    const cols = 8 + (showNet ? 1 : 0) + (isFd ? 1 : 0)
    return (
      <table>
        <thead>
          <tr>
            <th>Holding</th>
            <th>Opened</th>
            <th className="num">Invested</th>
            <th className="num">Redeemed</th>
            {showNet && <th className="num">Net</th>}
            <th className="num">Returns</th>
            <th className="num">Latest value</th>
            <th>As of</th>
            {isFd && <th className="num">Rate p.a.</th>}
            <th>Maturity</th>
          </tr>
        </thead>
        <tbody>
          {rows.map((h) => {
            const isOpen = (c: string) => cell?.id === h.id && cell?.kind === c
            const amt = (c: string, v: number | null | undefined, extra = '') => (
              <td
                className={'num ' + extra}
                style={{ cursor: 'pointer', userSelect: 'none' }}
                title="Show the transactions behind this amount"
                onClick={(e) => {
                  e.stopPropagation()
                  toggleCell(h.id, c)
                }}
              >
                <span className="muted">{isOpen(c) ? '▾' : '▸'}</span> {c === 'net' ? <b>{inr(v)}</b> : inr(v)}
              </td>
            )
            return (
              <Fragment key={h.id}>
                <tr style={{ cursor: 'pointer' }} {...activatable(() => open(h.id))}>
                  <td>{h.name}</td>
                  <td>{h.openedOn}</td>
                  {amt('invested', h.investedPaise)}
                  {amt('redeemed', h.redeemedPaise)}
                  {showNet && amt('net', (h.investedPaise ?? 0) - (h.redeemedPaise ?? 0))}
                  {amt('returns', h.returnsPaise, 'credit')}
                  {amt('value', h.latestValuePaise)}
                  <td>{h.latestValueDate}</td>
                  {isFd && <td className="num">{h.interestRateBps != null ? (h.interestRateBps / 100).toFixed(2) + '%' : '—'}</td>}
                  <td>
                    {h.maturityDate}
                    {h.maturityAmountPaise ? ' · ' + inr(h.maturityAmountPaise) : ''}
                  </td>
                </tr>
                {cell && cell.id === h.id && (
                  <tr>
                    <td colSpan={cols} style={{ background: '#f7f8fa', padding: 12 }}>
                      <CellDetail kind={cell.kind} name={h.name} rows={cellRows} err={cellErr} total={cell.kind === 'value' ? h.latestValuePaise : undefined} />
                    </td>
                  </tr>
                )}
              </Fragment>
            )
          })}
        </tbody>
        <GroupTotal rows={rows} isFd={isFd} showNet={showNet} />
      </table>
    )
  }

  return (
    <>
      <h1>Investments</h1>
      {(error || err) && <div className="error">{error || err}</div>}
      <DateFilter range={range} onChange={setRange} />
      <div className="totals">
        <div>
          {ranged ? 'Invested in period' : 'Invested to date'}
          <b>{inr(sum('investedPaise'))}</b>
        </div>
        <div>
          {ranged ? 'Returns in period' : 'Returns received'}
          <b>{inr(sum('returnsPaise'))}</b>
        </div>
        <div>
          {ranged ? 'Value at end of period' : 'Latest known value'}
          <b>{inr(sum('latestValuePaise'))}</b>
        </div>
        {data?.some((h) => h.kind === 'family') && (
          <div>
            Sent to family (net of money received back)<b>{inr(family)}</b>
          </div>
        )}
      </div>
      {unlinked.data && unlinked.data.total > 0 && (
        <div className="error">
          {unlinked.data.total} investment transaction{unlinked.data.total > 1 ? 's are' : ' is'} not linked to a holding, so not counted above.{' '}
          <Link to="/transactions?unlinkedInvestment=1">Review and link them</Link>
        </div>
      )}
      <button onClick={() => setAdding(true)}>+ Add holding</button>
      {adding && (
        <AddHolding
          onDone={() => {
            setAdding(false)
            reload()
          }}
        />
      )}
      {unpairedTotal > 0 && (
        <div className="error">
          {unpairedTotal} redemption{unpairedTotal > 1 ? 's are' : ' is'} not paired with an investment, so none of the money counts as returns yet. Pair{' '}
          {unpairedTotal > 1 ? 'them' : 'it'} in:{' '}
          {unpaired.map((h) => (
            <button key={h.id} className="secondary" style={{ marginRight: 6 }} onClick={() => open(h.id)}>
              {h.name} ({h.unpairedCount})
            </button>
          ))}
        </div>
      )}
      {groups.map((k) => (
        <div key={k}>
          <h2>{LABEL[k]}</h2>
          {table(
            active.filter((h) => h.kind === k),
            k === 'fd',
            ranged || k === 'family' || k === 'ppf',
          )}
        </div>
      ))}
      {redeemed.length > 0 && (
        <div>
          <h2>Redeemed</h2>
          {table(redeemed, false, ranged)}
        </div>
      )}
      {ranged && data && data.length === 0 && <p className="muted">No investment activity in this date range.</p>}
      {all && all.length === 0 && (
        <p className="muted">No holdings yet. Importing a statement creates FD / Zerodha / Shares holdings automatically; you can also add one by hand.</p>
      )}
      {sel && (
        <Holding
          h={sel}
          range={range}
          onChange={() => {
            open(sel.id)
            reload()
          }}
          setErr={setErr}
        />
      )}
    </>
  )
}

/** Totals row under one kind's table. A holding with no recorded value adds nothing to "Latest value". */
function GroupTotal({ rows, isFd, showNet }: { rows: InvestmentRow[]; isFd: boolean; showNet: boolean }) {
  const sum = (k: NumericField<InvestmentRow>) => rows.reduce((a, h) => a + (h[k] ?? 0), 0)
  const valued = rows.some((h) => h.latestValuePaise != null)
  return (
    <tfoot>
      <tr style={{ fontWeight: 600, background: '#f7f8fa' }}>
        <td>Total</td>
        <td />
        <td className="num">{inr(sum('investedPaise'))}</td>
        <td className="num">{inr(sum('redeemedPaise'))}</td>
        {showNet && <td className="num">{inr(sum('investedPaise') - sum('redeemedPaise'))}</td>}
        <td className="num credit">{inr(sum('returnsPaise'))}</td>
        <td className="num">{inr(valued ? sum('latestValuePaise') : null)}</td>
        <td />
        {isFd && <td />}
        <td />
      </tr>
    </tfoot>
  )
}

const CELL_LABEL: Record<string, string> = {
  invested: 'Invested',
  redeemed: 'Redeemed',
  net: 'Net (invested − redeemed)',
  returns: 'Returns',
  value: 'Value history',
}

function CellDetail({ kind, name, rows, err, total }: { kind: string; name: string; rows: CellRow[] | null; err: string | null; total?: number | null }) {
  const label = CELL_LABEL[kind] ?? kind
  return (
    <>
      <div className="muted" style={{ marginBottom: 6 }}>
        {label} · {name}
      </div>
      {err && <div className="error">{err}</div>}
      {!rows && !err && <div className="muted">Loading…</div>}
      {rows && kind === 'value' && (
        <table>
          <thead>
            <tr>
              <th>As of</th>
              <th>Source</th>
              <th className="num">Value</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={r.id ?? i}>
                <td>{r.asOf}</td>
                <td className="muted">{r.source}</td>
                <td className="num">{i === 0 ? <b>{inr(r.valuePaise)}</b> : inr(r.valuePaise)}</td>
              </tr>
            ))}
            <tr>
              <td colSpan={3}>
                <strong>
                  {rows.length === 0
                    ? 'No value recorded yet. Add one from the holding panel.'
                    : `Latest value shown: ${inr(total)} (the most recent entry above)`}
                </strong>
              </td>
            </tr>
          </tbody>
        </table>
      )}
      {rows && kind !== 'value' && (
        <table>
          <thead>
            <tr>
              <th>ID</th>
              <th>Date</th>
              <th>Account</th>
              <th>Description</th>
              <th>Category</th>
              <th>Type</th>
              <th className="num">Amount</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r, i) => (
              <tr key={r.id ?? 'opening-' + i}>
                <td className="muted">{r.id != null ? '#' + r.id : '—'}</td>
                <td>{r.txnDate ?? <span className="muted">—</span>}</td>
                <td>{r.account ?? <span className="muted">—</span>}</td>
                <td>{r.description}</td>
                <td>{r.category ?? <span className="muted">—</span>}</td>
                <td>{r.txnType}</td>
                <td className={'num ' + r.direction}>
                  {(r.amountPaise ?? 0) < 0 ? '' : r.direction === 'debit' ? '-' : '+'}
                  {inr(r.amountPaise)}
                </td>
              </tr>
            ))}
            <tr>
              <td colSpan={6}>
                <strong>
                  Total {label.toLowerCase()} ({rows.length} {rows.length === 1 ? 'entry' : 'entries'})
                </strong>
              </td>
              <td className="num">
                <strong>{inr(rows.reduce((t, r) => t + (r.netPaise ?? 0), 0))}</strong>
              </td>
            </tr>
          </tbody>
        </table>
      )}
    </>
  )
}

function DateFilter({ range, onChange }: { range: { from: string; to: string }; onChange: (r: { from: string; to: string }) => void }) {
  const list = presets()
  const active = list.find((p) => p.from === range.from && p.to === range.to)
  return (
    <div className="row">
      <label>
        Period
        <select
          value={active?.label ?? 'custom'}
          onChange={(e) => {
            const p = list.find((x) => x.label === e.target.value)
            if (p) onChange({ from: p.from, to: p.to })
          }}
        >
          {list.map((p) => (
            <option key={p.label} value={p.label}>
              {p.label}
            </option>
          ))}
          {!active && <option value="custom">Custom range</option>}
        </select>
      </label>
      <label>
        From
        <input type="date" value={range.from} max={range.to || undefined} onChange={(e) => onChange({ ...range, from: e.target.value })} />
      </label>
      <label>
        To
        <input type="date" value={range.to} min={range.from || undefined} onChange={(e) => onChange({ ...range, to: e.target.value })} />
      </label>
      {(range.from || range.to) && (
        <button className="secondary" onClick={() => onChange({ from: '', to: '' })}>
          Clear
        </button>
      )}
    </div>
  )
}

function Holding({
  h,
  range,
  onChange,
  setErr,
}: {
  h: InvestmentDetail
  range: { from: string; to: string }
  onChange: () => void
  setErr: (s: string | null) => void
}) {
  const txns = useApi<TransactionList<TxnRow>>(
    '/transactions?investmentId=' + h.id + '&limit=200' + (range.from ? '&from=' + range.from : '') + (range.to ? '&to=' + range.to : ''),
  )
  const [v, setV] = useState({ asOf: new Date().toISOString().slice(0, 10), value: '' })
  const [vid, setVid] = useState(uuid)
  const save = async () => {
    try {
      await api(`/investments/${h.id}/valuations`, json('POST', { ...v, clientRequestId: vid }))
      setVid(uuid())
      setV({ ...v, value: '' })
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <div className="card" style={{ marginTop: 16 }}>
      <h2 style={{ marginTop: 0 }}>{h.name}</h2>
      {(range.from || range.to) && (
        <p className="muted">
          Showing {range.from || 'start'} to {range.to || 'today'}
        </p>
      )}
      <div className="totals">
        <div>
          Invested<b>{inr(h.investedPaise)}</b>
        </div>
        <div>
          Redeemed<b>{inr(h.redeemedPaise)}</b>
        </div>
        <div>
          Returns<b>{inr(h.returnsPaise)}</b>
        </div>
        <div>
          Value<b>{inr(h.latestValuePaise)}</b>
        </div>
      </div>
      {h.companies?.length > 0 && <p className="muted">Dividend payers: {h.companies.map((c) => c.name).join(', ')}</p>}
      <Redemptions key={'r' + h.id} holdingId={h.id} reloadKey={txns.data?.items.map((t) => [t.id, t.txnType].join()).join('|')} onChange={onChange} />
      {!!h.hasLedger && <PpfPanel key={h.id} h={h} onChange={onChange} setErr={setErr} />}
      {h.kind === 'fd' && <FdTerms key={h.id + ':' + h.interestRateBps + h.maturityDate + h.maturityAmountPaise} h={h} onChange={onChange} setErr={setErr} />}
      <div className="row">
        <label>
          Value as of
          <input type="date" value={v.asOf} onChange={(e) => setV({ ...v, asOf: e.target.value })} />
        </label>
        <label>
          Value (₹)
          <input value={v.value} onChange={(e) => setV({ ...v, value: e.target.value })} />
        </label>
        <button disabled={!v.value} onClick={save}>
          Update value
        </button>
      </div>
      <h2>Value history</h2>
      <table style={{ width: 'auto' }}>
        <tbody>
          {h.valuations.map((x, i) => (
            <tr key={i}>
              <td>{x.asOf}</td>
              <td className="num">{inr(x.valuePaise)}</td>
              <td className="muted">{x.source}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <h2>Link transactions by ID</h2>
      <BulkLink
        key={h.id}
        holdings={[]}
        reloadHoldings={() => {}}
        fixedHolding={h.id}
        fixedName={h.name}
        fixedKind={h.kind}
        onChanged={() => {
          txns.reload()
          onChange()
        }}
        onDone={() => {}}
      />
      <h2>Linked transactions</h2>
      <table>
        <tbody>
          {txns.data?.items.map((t) => (
            <tr key={t.id}>
              <td className="muted">#{t.id}</td>
              <td>{t.txnDate}</td>
              <td>{t.account}</td>
              <td>{t.counterpartyName}</td>
              <td>{t.txnType}</td>
              <td className={'num ' + t.direction}>
                {t.direction === 'debit' ? '-' : '+'}
                {inr(t.amountPaise)}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function missing(h: Parameters<typeof fdInputs>[0], rate: number | null, maturityDate: string) {
  const { principal, start } = fdInputs(h)
  if (rate == null) return 'Enter the interest rate to calculate the maturity amount.'
  if (!maturityDate) return 'Enter the maturity date to calculate the maturity amount.'
  if (!start) return 'Cannot calculate: this FD has no start date. Link the debit transaction that opened it, or set its opened-on date.'
  if (!(principal > 0)) return 'Cannot calculate: no invested amount is linked to this FD yet.'
  return 'Cannot calculate: the maturity date must be after the start date (' + String(start).slice(0, 10) + ').'
}

function FdTerms({ h, onChange, setErr }: { h: InvestmentDetail; onChange: () => void; setErr: (s: string | null) => void }) {
  const [t, setT] = useState({
    interestRate: h.interestRateBps != null ? String(h.interestRateBps / 100) : '',
    maturityDate: h.maturityDate ?? '',
    maturityAmount: h.maturityAmountPaise != null ? String(h.maturityAmountPaise / 100) : '',
  })
  const rate = t.interestRate.trim() === '' || isNaN(Number(t.interestRate)) ? null : Math.round(Number(t.interestRate) * 100)
  const calc = fdMaturityPaise({ ...h, interestRateBps: rate, maturityDate: t.maturityDate })
  // whenever the rate or maturity date changes, fill the maturity amount with the calculated value; it stays editable before saving
  const edit = (patch: Partial<typeof t>) => {
    const n = { ...t, ...patch }
    const r = n.interestRate.trim() === '' || isNaN(Number(n.interestRate)) ? null : Math.round(Number(n.interestRate) * 100)
    const c = fdMaturityPaise({ ...h, interestRateBps: r, maturityDate: n.maturityDate })
    setT(c != null ? { ...n, maturityAmount: (c / 100).toFixed(2) } : n)
  }
  const save = async () => {
    try {
      await api(`/investments/${h.id}/terms`, json('PUT', t))
      setErr(null)
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <>
      <h2>FD terms</h2>
      <div className="row">
        <label>
          Interest rate (% p.a.)
          <input value={t.interestRate} onChange={(e) => edit({ interestRate: e.target.value })} />
        </label>
        <label>
          Maturity date
          <input type="date" value={t.maturityDate} onChange={(e) => edit({ maturityDate: e.target.value })} />
        </label>
        <label>
          Maturity amount (₹)
          <input value={t.maturityAmount} onChange={(e) => setT({ ...t, maturityAmount: e.target.value })} />
        </label>
        <button onClick={save}>Save terms</button>
      </div>
      {calc != null ? (
        <p>
          Calculated maturity amount (quarterly compounding): <b>{inr(calc)}</b>{' '}
          <span className="muted">
            · interest {inr(calc - fdInputs(h).principal)} on {inr(fdInputs(h).principal)} from {String(fdInputs(h).start).slice(0, 10)} to {t.maturityDate}.
            Click Save terms to store it.
          </span>
        </p>
      ) : (
        <p className="muted">{missing(h, rate, t.maturityDate)}</p>
      )}
    </>
  )
}

function AddHolding({ onDone }: { onDone: () => void }) {
  const [requestId] = useState(uuid)
  const [f, setF] = useState({
    kind: 'mutual_fund',
    institution: '',
    name: '',
    openedOn: '',
    invested: '',
    currentValue: '',
    asOf: new Date().toISOString().slice(0, 10),
    maturityDate: '',
    maturityAmount: '',
    interestRate: '',
  })
  const [err, setErr] = useState<string | null>(null)
  const submit = async () => {
    try {
      await api('/investments', json('POST', { ...f, clientRequestId: requestId }))
      onDone()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const inp = (k: keyof typeof f, label: string, type = 'text') => (
    <label>
      {label}
      <input type={type} value={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.value })} />
    </label>
  )
  return (
    <div className="card" style={{ marginTop: 10 }}>
      {err && <div className="error">{err}</div>}
      <div className="row">
        <label>
          Kind
          <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
            {KINDS.map((k) => (
              <option key={k} value={k}>
                {LABEL[k]}
              </option>
            ))}
          </select>
        </label>
        {inp('institution', 'Institution')}
        {inp('name', 'Name')}
        {inp('openedOn', 'Opened on', 'date')}
        {inp('invested', 'Invested so far (₹)')}
        {inp('currentValue', 'Current value (₹)')}
        {inp('asOf', 'Value as of', 'date')}
        {f.kind === 'fd' && inp('interestRate', 'Interest rate (% p.a.)')}
        {inp('maturityDate', 'Maturity date', 'date')}
        {inp('maturityAmount', 'Maturity amount (₹)')}
        <button disabled={!f.institution || !f.name} onClick={submit}>
          Add
        </button>
        <button className="secondary" onClick={onDone}>
          Cancel
        </button>
      </div>
    </div>
  )
}
