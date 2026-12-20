import { Fragment, useState } from 'react'
import { api, errMsg, inr, useApi } from '../api'
import { activatable } from '../a11y'
import type { FlowTransaction, MoneyFlowMonth, SanityRow } from '../types'
import { TrendChart } from '../charts'
import { downloadCsv, rupees, toCsv } from '../csv'

const monthLabel = (ym: string) => {
  const [y, m] = ym.split('-').map(Number)
  return new Date(y, m - 1, 1).toLocaleString('en-IN', { month: 'short', year: 'numeric' })
}

/** Indian financial year of a YYYY-MM month, named by its starting year: 2025 = Apr 2025 – Mar 2026. */
const fyOf = (ym: string) => {
  const [y, m] = ym.split('-').map(Number)
  return m >= 4 ? y : y - 1
}
const fyLabel = (start: number) => `FY ${start}-${String(start + 1).slice(-2)}`

/** Card-bill money no imported statement itemises. It stands in for those purchases, so it is part of total spend. */
type SpendParts = Pick<MoneyFlowMonth, 'spendPaise' | 'cardBillsPaise' | 'cardBillsCoveredPaise'>
const unlinked = (m: SpendParts) => m.cardBillsPaise - m.cardBillsCoveredPaise
const totalSpend = (m: SpendParts) => m.spendPaise + unlinked(m)

const FIELDS = [
  'incomePaise',
  'spendPaise',
  'cardSpendPaise',
  'cardBillsPaise',
  'cardBillsCoveredPaise',
  'investedPaise',
  'cardInvestedPaise',
  'redeemedPaise',
  'returnsPaise',
  'ppfInterestPaise',
  'familyPaise',
  'selfOutPaise',
  'selfInPaise',
] as const satisfies readonly (keyof MoneyFlowMonth)[]

/** Small second line under Spend, Card bills paid, Invested and Investment returns. */
function note(kind: string, m: SpendParts & Pick<MoneyFlowMonth, 'cardSpendPaise' | 'investedPaise' | 'cardInvestedPaise' | 'ppfInterestPaise'>) {
  if (kind === 'spend' && (m.cardSpendPaise !== 0 || unlinked(m) > 0))
    return `${inr(m.spendPaise - m.cardSpendPaise)} bank · ${inr(m.cardSpendPaise)} card statements · ${inr(unlinked(m))} bills without statement`
  if (kind === 'cardBills' && m.cardBillsPaise > 0) return `${inr(m.cardBillsCoveredPaise)} linked · ${inr(unlinked(m))} unlinked`
  if (kind === 'invested' && m.cardInvestedPaise > 0) return `${inr(m.investedPaise - m.cardInvestedPaise)} bank · ${inr(m.cardInvestedPaise)} credit card`
  if (kind === 'returns' && m.ppfInterestPaise > 0) return `+ ${inr(m.ppfInterestPaise)} PPF interest, not in this figure`
  return null
}

export default function MoneyFlow() {
  const flow = useApi<MoneyFlowMonth[]>('/money-flow')
  const sanity = useApi<SanityRow[]>('/sanity')
  const [open, setOpen] = useState<{ month: string; kind: string } | null>(null)
  const [rows, setRows] = useState<FlowTransaction[] | null>(null)
  const [err, setErr] = useState<string | null>(null)
  const [period, setPeriod] = useState('all')
  const years = [...new Set((flow.data ?? []).map((m) => fyOf(m.month)))]
  const months = (flow.data ?? []).filter((m) => period === 'all' || String(fyOf(m.month)) === period)
  const total = Object.fromEntries(FIELDS.map((f) => [f, months.reduce((t, m) => t + m[f], 0)])) as Record<(typeof FIELDS)[number], number>
  const value = (kind: string, field: string, m: SpendParts) => (kind === 'spend' ? totalSpend(m) : (m as unknown as Record<string, number>)[field])
  const toggle = (month: string, kind: string) => {
    if (open?.month === month && open.kind === kind) {
      setOpen(null)
      return
    }
    setOpen({ month, kind })
    setRows(null)
    setErr(null)
    const get = (k: string) => api<FlowTransaction[]>(`/money-flow/${month}/${k}`)
    // spend also lists the card-bill payments no statement accounts for, counted for that unaccounted part only
    const load =
      kind !== 'spend'
        ? get(kind)
        : Promise.all([get('spend'), get('cardBills')]).then(([spend, bills]) =>
            [...spend, ...bills.filter((b) => (b.uncoveredPaise ?? 0) > 0).map((b) => ({ ...b, netPaise: b.uncoveredPaise }))].sort(
              (a, b) => b.txnDate.localeCompare(a.txnDate) || b.id - a.id,
            ),
          )
    load.then(setRows).catch((e) => setErr(errMsg(e)))
  }
  const sum = (kind: string) => rows?.reduce((t, r) => t + (kind === 'spend' || kind === 'family' ? (r.netPaise ?? 0) : (r.amountPaise ?? 0)), 0) ?? 0
  const exportCsv = () =>
    downloadCsv(
      `money-flow-${period === 'all' ? 'all-time' : fyLabel(Number(period)).replace(' ', '-')}.csv`,
      toCsv(
        ['Month', 'Income', 'Total spend', 'Card bills paid', 'Invested', 'Redeemed', 'Investment returns', 'Family (net)', 'Self out', 'Self in'],
        months.map((m) => [
          m.month,
          rupees(m.incomePaise),
          rupees(totalSpend(m)),
          rupees(m.cardBillsPaise),
          rupees(m.investedPaise),
          rupees(m.redeemedPaise),
          rupees(m.returnsPaise),
          rupees(m.familyPaise),
          rupees(m.selfOutPaise),
          rupees(m.selfInPaise),
        ]),
      ),
    )
  const COVER = { kind: 'uncounted', label: 'Transactions not counted in any column', field: '', cls: '' }
  const COLS: { kind: string; label: string; field: string; cls: string }[] = [
    { kind: 'income', label: 'Income', field: 'incomePaise', cls: 'credit' },
    { kind: 'spend', label: 'Total spend', field: 'spendPaise', cls: 'debit key' },
    { kind: 'cardBills', label: 'Card bills paid', field: 'cardBillsPaise', cls: 'key' },
    { kind: 'invested', label: 'Invested', field: 'investedPaise', cls: '' },
    { kind: 'redeemed', label: 'Redeemed', field: 'redeemedPaise', cls: '' },
    { kind: 'returns', label: 'Investment returns', field: 'returnsPaise', cls: 'credit' },
    { kind: 'family', label: 'Family (net)', field: 'familyPaise', cls: '' },
    { kind: 'selfOut', label: 'Self transfers out', field: 'selfOutPaise', cls: '' },
    { kind: 'selfIn', label: 'Self transfers in', field: 'selfInPaise', cls: '' },
  ]
  return (
    <>
      <h1>Monthly money flow</h1>
      <div className="row">
        <label>
          Totals for
          <select
            value={period}
            onChange={(e) => {
              setPeriod(e.target.value)
              setOpen(null)
            }}
          >
            <option value="all">All time</option>
            {years.map((y) => (
              <option key={y} value={String(y)}>
                {fyLabel(y)} (Apr {y} – Mar {y + 1})
              </option>
            ))}
          </select>
        </label>
      </div>
      {flow.error && <div className="error">{flow.error}</div>}
      {months.length > 0 && (
        <>
          <TrendChart points={[...months].reverse().map((m) => ({ label: monthLabel(m.month), income: m.incomePaise, spend: totalSpend(m) }))} />
          <p>
            <button className="secondary" onClick={exportCsv}>
              Export months as CSV
            </button>
          </p>
        </>
      )}
      {flow.data && (
        <div className="totals">
          <div>
            <span className="muted">Total income</span>
            <b className="credit">{inr(total.incomePaise)}</b>
          </div>
          <div>
            <span className="muted">Total spend</span>
            <b className="debit">{inr(totalSpend(total))}</b>
            <span className="muted">{inr(total.spendPaise - total.cardSpendPaise)} from bank accounts</span>
            <span className="muted">{inr(total.cardSpendPaise)} on imported card statements</span>
            <span className="muted">{inr(unlinked(total))} card bills with no statement (unlinked)</span>
          </div>
          <div>
            <span className="muted">Card bills paid</span>
            <b>{inr(total.cardBillsPaise)}</b>
            <span className="muted">{inr(total.cardBillsCoveredPaise)} linked to a statement</span>
            <span className="muted">{inr(unlinked(total))} unlinked</span>
          </div>
          <div>
            <span className="muted">Total invested</span>
            <b>{inr(total.investedPaise)}</b>
            <span className="muted">{inr(total.cardInvestedPaise)} using credit card</span>
            <span className="muted">{inr(total.redeemedPaise)} redeemed</span>
            <span className="muted">{inr(total.investedPaise - total.redeemedPaise)} net</span>
          </div>
          <div>
            <span className="muted">Investment returns (received in bank)</span>
            <b className="credit">{inr(total.returnsPaise)}</b>
            {total.ppfInterestPaise > 0 && (
              <>
                <span className="muted">+ {inr(total.ppfInterestPaise)} PPF interest, which stays in the PPF account</span>
                <span className="muted">= {inr(total.returnsPaise + total.ppfInterestPaise)}, the returns on the Investments tab</span>
              </>
            )}
          </div>
          <div>
            <span className="muted">Sent to family (net of money received back)</span>
            <b>{inr(total.familyPaise)}</b>
          </div>
        </div>
      )}
      <p className="muted">
        <strong>Total spend</strong> is purchases from bank accounts and imported card statements, net of refunds, plus the part of card-bill payments that no
        statement covers (counted in the month paid). Investments, money sent to family and self transfers are left out. <strong>Card bills paid</strong> is all
        money sent to your cards. Don't add it to Total spend.
      </p>
      <table>
        <thead>
          <tr>
            <th>Month</th>
            {COLS.map((c) => (
              <th key={c.kind} className={'num' + (c.cls.includes('key') ? ' key' : '')}>
                {c.label}
                {c.kind === 'spend' && <div className="muted">incl. unlinked card bills</div>}
              </th>
            ))}
            <th className="num" title="Transactions counted in a column ÷ all transactions that month. Click for the ones left out.">
              Coverage
            </th>
          </tr>
        </thead>
        <tbody>
          {months.map((m) => {
            const sel = open && open.month === m.month ? [...COLS, COVER].find((c) => c.kind === open.kind) : undefined
            return (
              <Fragment key={m.month}>
                <tr>
                  <td style={{ whiteSpace: 'nowrap' }}>{monthLabel(m.month)}</td>
                  {COLS.map((c) => {
                    const isOpen = sel?.kind === c.kind
                    return (
                      <td
                        key={c.kind}
                        className={'num ' + c.cls}
                        style={{ cursor: 'pointer', userSelect: 'none' }}
                        title="Show the transactions behind this amount"
                        {...activatable(() => toggle(m.month, c.kind), isOpen, true)}
                      >
                        <span className="muted">{isOpen ? '▾' : '▸'}</span> {inr(value(c.kind, c.field, m))}
                        {note(c.kind, m) && (
                          <div className="muted" style={{ fontSize: 11 }}>
                            {note(c.kind, m)}
                          </div>
                        )}
                      </td>
                    )
                  })}
                  <td
                    className={'num ' + (m.countedCount === m.totalCount ? 'ok' : 'bad')}
                    style={{ cursor: 'pointer', userSelect: 'none' }}
                    title={`${m.countedCount} of ${m.totalCount} transactions are counted in a column. Click to see the rest.`}
                    {...activatable(() => toggle(m.month, COVER.kind), sel?.kind === COVER.kind, true)}
                  >
                    <span className="muted">{sel?.kind === COVER.kind ? '▾' : '▸'}</span>{' '}
                    {m.totalCount ? ((100 * m.countedCount) / m.totalCount).toFixed(1) : '100.0'}%
                    <span className="muted">
                      {' '}
                      ({m.countedCount}/{m.totalCount})
                    </span>
                  </td>
                </tr>
                {sel && (
                  <tr>
                    <td colSpan={11} style={{ background: '#f7f8fa', padding: 12 }}>
                      <div className="muted" style={{ marginBottom: 6 }}>
                        {sel.label} · {monthLabel(m.month)}
                      </div>
                      {err && <div className="error">{err}</div>}
                      {!rows && !err && <div className="muted">Loading…</div>}
                      {rows && (
                        <table>
                          <thead>
                            <tr>
                              <th>ID</th>
                              <th>Date</th>
                              <th>Account</th>
                              <th>Description</th>
                              <th>Category</th>
                              <th>Holding</th>
                              <th>Type</th>
                              <th className="num">Amount</th>
                            </tr>
                          </thead>
                          <tbody>
                            {rows.map((r) => (
                              <tr key={r.id}>
                                <td className="muted">#{r.id}</td>
                                <td>{r.txnDate}</td>
                                <td>{r.account}</td>
                                <td>{r.description}</td>
                                <td>{r.category ?? <span className="muted">—</span>}</td>
                                <td>{r.investment ?? <span className="muted">—</span>}</td>
                                <td>{r.txnType}</td>
                                <td className={'num ' + r.direction}>
                                  {(r.amountPaise ?? 0) < 0 ? '' : r.direction === 'debit' ? '-' : '+'}
                                  {inr(r.amountPaise)}
                                </td>
                              </tr>
                            ))}
                            {sel.kind === COVER.kind ? (
                              <tr>
                                <td colSpan={8}>
                                  <strong>
                                    {rows.length === 0
                                      ? 'Every transaction this month is counted in a column.'
                                      : `${rows.length} transactions not counted in any column`}
                                  </strong>
                                </td>
                              </tr>
                            ) : (
                              <tr>
                                <td colSpan={7}>
                                  <strong>
                                    Total {sel.label.toLowerCase()} ({rows.length} transactions)
                                  </strong>
                                </td>
                                <td className="num">
                                  <strong>{inr(sum(sel.kind))}</strong>
                                </td>
                              </tr>
                            )}
                          </tbody>
                        </table>
                      )}
                    </td>
                  </tr>
                )}
              </Fragment>
            )
          })}
          {months.length > 1 && (
            <tr>
              <td>
                <strong>Total</strong>
              </td>
              {COLS.map((c) => (
                <td key={c.kind} className={'num ' + c.cls}>
                  <strong>{inr(value(c.kind, c.field, total))}</strong>
                  {note(c.kind, total) && (
                    <div className="muted" style={{ fontSize: 11 }}>
                      {note(c.kind, total)}
                    </div>
                  )}
                </td>
              ))}
              <td />
            </tr>
          )}
        </tbody>
      </table>

      <h2>Sanity panel: per account, per month</h2>
      <table>
        <thead>
          <tr>
            <th>Month</th>
            <th>Account</th>
            <th className="num">Opening</th>
            <th className="num">Total in</th>
            <th className="num">Total out</th>
            <th className="num">…of which self transfers in / out</th>
            <th className="num">…of which invested / redeemed</th>
            <th className="num">Closing</th>
            <th>Matches</th>
          </tr>
        </thead>
        <tbody>
          {sanity.data?.map((m, i) => (
            <tr key={i}>
              <td>{m.month}</td>
              <td>{m.account}</td>
              <td className="num">{inr(m.openingPaise)}</td>
              <td className="num credit">{inr(m.inPaise)}</td>
              <td className="num debit">{inr(m.outPaise)}</td>
              <td className="num">
                {inr(m.selfInPaise)} / {inr(m.selfOutPaise)}
              </td>
              <td className="num">
                {inr(m.investedPaise)} / {inr(m.redeemedPaise)}
              </td>
              <td className="num">{inr(m.closingPaise)}</td>
              <td>
                {m.matchesStatement === null ? (
                  <span className="muted">no statement</span>
                ) : m.matchesStatement && m.reconciles ? (
                  <span className="ok">✓</span>
                ) : (
                  <span className="bad">✗</span>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </>
  )
}
