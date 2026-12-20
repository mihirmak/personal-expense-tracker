import { Fragment, useEffect, useMemo, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { api, errMsg, inr, useApi } from '../api'
import type { CategoryTotal, DrillRow, PeriodMonth, PeriodReport, PeriodTotals } from '../types'

type Mode = 'month' | 'fy' | 'custom'
type Drill = { kind: 'income' | 'spend' | 'cardBills'; categoryId?: string; month?: string; label: string }

const pad = (n: number) => String(n).padStart(2, '0')
const iso = (d: Date) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`
const lastDayOfMonth = (ym: string) => {
  const [y, m] = ym.split('-').map(Number)
  return `${ym}-${pad(new Date(y, m, 0).getDate())}`
}
const shiftMonth = (ym: string, by: number) => {
  const [y, m] = ym.split('-').map(Number)
  const d = new Date(y, m - 1 + by, 1)
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}`
}
/** Indian financial year that a date falls in, named by its starting year: 2025 = 1 Apr 2025 – 31 Mar 2026. */
const fyOf = (isoDate: string) => {
  const [y, m] = isoDate.split('-').map(Number)
  return m >= 4 ? y : y - 1
}
const fyLabel = (start: number) => `FY ${start}-${String(start + 1).slice(-2)}`
const monthLabel = (ym: string) => {
  const [y, m] = ym.split('-').map(Number)
  return new Date(y, m - 1, 1).toLocaleString('en-IN', { month: 'short', year: 'numeric' })
}
const pct = (part: number, whole: number) => (whole > 0 ? (100 * part) / whole : 0)

export default function Reports() {
  const [sp, setSp] = useSearchParams()
  const bounds = useApi<{ firstDate: string | null; lastDate: string | null }>('/period-report/bounds')
  const today = iso(new Date())
  const mode = (sp.get('mode') as Mode) || 'month'
  const month = sp.get('month') || today.slice(0, 7)
  const fy = Number(sp.get('fy') || fyOf(today))
  const customFrom = sp.get('from') || `${today.slice(0, 7)}-01`
  const customTo = sp.get('to') || today

  const update = (changes: Record<string, string>) => {
    const n = new URLSearchParams(sp)
    for (const [k, v] of Object.entries(changes)) n.set(k, v)
    setSp(n, { replace: true })
  }

  const [from, to] = mode === 'month' ? [`${month}-01`, lastDayOfMonth(month)] : mode === 'fy' ? [`${fy}-04-01`, `${fy + 1}-03-31`] : [customFrom, customTo]
  const invalid = mode === 'custom' && (!from || !to || to < from)

  // financial years that have data (plus the current one), newest first
  const fyOptions = useMemo(() => {
    const first = bounds.data?.firstDate ? fyOf(bounds.data.firstDate) : fyOf(today)
    const last = Math.max(bounds.data?.lastDate ? fyOf(bounds.data.lastDate) : fyOf(today), fyOf(today))
    const out: number[] = []
    for (let y = last; y >= Math.min(first, fy); y--) out.push(y)
    return out
  }, [bounds.data, fy, today])

  const [data, setData] = useState<PeriodReport | null>(null)
  const [err, setErr] = useState<string | null>(null)
  useEffect(() => {
    if (invalid) return
    setErr(null)
    api<PeriodReport>(`/period-report?from=${from}&to=${to}`)
      .then(setData)
      .catch((e) => setErr(errMsg(e)))
  }, [from, to, invalid])

  const [drill, setDrill] = useState<Drill | null>(null)
  const [rows, setRows] = useState<DrillRow[] | null>(null)
  const [drillErr, setDrillErr] = useState<string | null>(null)
  useEffect(() => {
    setDrill(null)
  }, [from, to])
  const openDrill = (d: Drill) => {
    const same = drill && drill.kind === d.kind && drill.categoryId === d.categoryId && drill.month === d.month
    if (same) {
      setDrill(null)
      return
    }
    setDrill(d)
    setRows(null)
    setDrillErr(null)
    const q = new URLSearchParams({ from, to, kind: d.kind })
    if (d.categoryId) q.set('categoryId', d.categoryId)
    if (d.month) q.set('month', d.month)
    api<DrillRow[]>('/period-report/transactions?' + q)
      .then(setRows)
      .catch((e) => setDrillErr(errMsg(e)))
  }
  const isOpen = (d: Omit<Drill, 'label'>) => drill?.kind === d.kind && drill.categoryId === d.categoryId && drill.month === d.month

  const t = data?.totals
  // a card-bill payment stands in for spend only for the part no imported card statement itemises (the backend returns just that part)
  const totalSpend = t ? t.spendPaise + (t.cardBillsPaise ?? 0) : 0
  const net = t ? t.incomePaise - totalSpend : 0
  // PPF interest is credited inside the PPF account: it grows what is invested but is not income
  const netInvested = t ? t.investedPaise - t.redeemedPaise + (t.ppfInterestPaise ?? 0) : 0
  const months: PeriodMonth[] = data?.byMonth ?? []
  const maxMonth = Math.max(1, ...months.map((m) => Math.max(m.incomePaise, m.spendPaise + m.cardBillsPaise)))

  const drillPanel = (colSpan: number) =>
    drill && (
      <tr>
        <td colSpan={colSpan} style={{ background: '#f7f8fa', padding: 12 }}>
          <div className="muted" style={{ marginBottom: 6 }}>
            {drill.label}
          </div>
          {drillErr && <div className="error">{drillErr}</div>}
          {!rows && !drillErr && <div className="muted">Loading…</div>}
          {rows && (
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
                {rows.map((r) => (
                  <tr key={r.id}>
                    <td>
                      <Link to={`/transactions?id=${r.id}`} className="muted">
                        #{r.id}
                      </Link>
                    </td>
                    <td>{r.txnDate}</td>
                    <td>{r.account}</td>
                    <td>{r.description}</td>
                    <td>{r.category ?? <span className="muted">—</span>}</td>
                    <td>{r.txnType}</td>
                    <td className={'num ' + r.direction}>
                      {r.direction === 'debit' ? '-' : '+'}
                      {inr(drill.kind === 'cardBills' ? r.uncoveredPaise : r.amountPaise)}
                      {drill.kind === 'cardBills' && r.uncoveredPaise !== r.amountPaise && <span className="muted"> of {inr(r.amountPaise)}</span>}
                    </td>
                  </tr>
                ))}
                <tr>
                  <td colSpan={7}>
                    <strong>{rows.length} transactions</strong>
                  </td>
                </tr>
              </tbody>
            </table>
          )}
        </td>
      </tr>
    )

  const categoryTable = (kind: 'income' | 'spend', list: CategoryTotal[], total: number, t: PeriodTotals) => (
    <table>
      <thead>
        <tr>
          <th>Category</th>
          <th className="num">Transactions</th>
          <th className="num">Amount</th>
          <th style={{ width: '35%' }}>Share</th>
        </tr>
      </thead>
      <tbody>
        {list.length === 0 && !(kind === 'spend' && t.cardBillsPaise > 0) && (
          <tr>
            <td colSpan={4} className="muted">
              No {kind} in this period.
            </td>
          </tr>
        )}
        {list.map((c) => {
          const key = { kind, categoryId: c.categoryId == null ? 'none' : String(c.categoryId) }
          const open = isOpen(key)
          return (
            <Fragment key={key.categoryId}>
              <tr
                style={{ cursor: 'pointer' }}
                title="Show these transactions"
                onClick={() => openDrill({ ...key, label: `${kind === 'spend' ? 'Spend' : 'Income'} · ${c.category} · ${from} to ${to}` })}
              >
                <td>
                  <span className="muted">{open ? '▾' : '▸'}</span> {c.parentCategory ? <span className="muted">{c.parentCategory} › </span> : null}
                  {c.category}
                </td>
                <td className="num">{c.count}</td>
                <td className={'num ' + (kind === 'spend' ? 'debit' : 'credit')}>{inr(c.amountPaise)}</td>
                <td>
                  <div className="bar-row">
                    <div className={'bar ' + kind} style={{ width: `${Math.max(0, pct(c.amountPaise, total))}%` }} />
                    <span className="muted">{pct(c.amountPaise, total).toFixed(1)}%</span>
                  </div>
                </td>
              </tr>
              {open && drillPanel(4)}
            </Fragment>
          )
        })}
        {kind === 'spend' && t.cardBillsPaise > 0 && (
          <Fragment>
            <tr
              style={{ cursor: 'pointer' }}
              title="Show credit-card bill payments"
              onClick={() => openDrill({ kind: 'cardBills', label: `Credit-card bills · ${from} to ${to}` })}
            >
              <td>
                <span className="muted">{isOpen({ kind: 'cardBills' }) ? '▾' : '▸'}</span> Credit-card bills not itemised by a card statement
                {t.cardBillsCoveredPaise > 0 && (
                  <div className="muted" style={{ fontSize: '0.85em' }}>
                    {inr(t.cardBillsCoveredPaise)} of bills is itemised on imported card statements, already in the categories above
                  </div>
                )}
              </td>
              <td className="num">{t.cardBillsCount}</td>
              <td className="num debit">{inr(t.cardBillsPaise)}</td>
              <td>
                <div className="bar-row">
                  <div className="bar spend" style={{ width: `${Math.max(0, pct(t.cardBillsPaise, total))}%` }} />
                  <span className="muted">{pct(t.cardBillsPaise, total).toFixed(1)}%</span>
                </div>
              </td>
            </tr>
            {isOpen({ kind: 'cardBills' }) && drillPanel(4)}
          </Fragment>
        )}
      </tbody>
    </table>
  )

  return (
    <>
      <h1>Income &amp; spend report</h1>

      <div className="card">
        <div className="row" style={{ marginBottom: 0 }}>
          <div className="seg">
            {(
              [
                ['month', 'Month'],
                ['fy', 'Financial year'],
                ['custom', 'Custom dates'],
              ] as [Mode, string][]
            ).map(([m, label]) => (
              <button key={m} className={mode === m ? '' : 'secondary'} onClick={() => update({ mode: m })}>
                {label}
              </button>
            ))}
          </div>
          {mode === 'month' && (
            <>
              <button className="secondary" onClick={() => update({ month: shiftMonth(month, -1) })} title="Previous month">
                ‹
              </button>
              <input type="month" aria-label="Month" value={month} onChange={(e) => e.target.value && update({ month: e.target.value })} />
              <button className="secondary" onClick={() => update({ month: shiftMonth(month, 1) })} title="Next month">
                ›
              </button>
            </>
          )}
          {mode === 'fy' && (
            <>
              <button className="secondary" onClick={() => update({ fy: String(fy - 1) })} title="Previous year">
                ‹
              </button>
              <select value={fy} onChange={(e) => update({ fy: e.target.value })}>
                {fyOptions.map((y) => (
                  <option key={y} value={y}>
                    {fyLabel(y)} (Apr {y} – Mar {y + 1})
                  </option>
                ))}
              </select>
              <button className="secondary" onClick={() => update({ fy: String(fy + 1) })} title="Next year">
                ›
              </button>
            </>
          )}
          {mode === 'custom' && (
            <>
              <label>
                From
                <input type="date" value={customFrom} max={customTo} onChange={(e) => update({ from: e.target.value })} />
              </label>
              <label>
                To
                <input type="date" value={customTo} min={customFrom} onChange={(e) => update({ to: e.target.value })} />
              </label>
              <button
                className="secondary"
                onClick={() => {
                  const d = new Date()
                  d.setMonth(d.getMonth() - 3)
                  update({ from: iso(d), to: today })
                }}
              >
                Last 3 months
              </button>
              <button
                className="secondary"
                onClick={() => {
                  const d = new Date()
                  d.setMonth(d.getMonth() - 12)
                  update({ from: iso(d), to: today })
                }}
              >
                Last 12 months
              </button>
              {bounds.data?.firstDate && (
                <button className="secondary" onClick={() => update({ from: bounds.data!.firstDate!, to: bounds.data!.lastDate! })}>
                  All time
                </button>
              )}
            </>
          )}
          <span className="muted" style={{ alignSelf: 'center' }}>
            {from} → {to}
          </span>
        </div>
      </div>

      {invalid && <div className="error">Pick a start date on or before the end date.</div>}
      {err && <div className="error">{err}</div>}

      {t && !invalid && (
        <>
          <div className="totals">
            <div>
              <span className="muted">Income</span>
              <b className="credit">{inr(t.incomePaise)}</b>
              <span className="muted">{t.incomeCount} transactions</span>
            </div>
            <div title="Spend plus credit-card bill payments">
              <span className="muted">Overall spend</span>
              <b className="debit">{inr(totalSpend)}</b>
              <span>
                ({inr(t.spendPaise)} spend + {inr(t.cardBillsPaise)} credit-card bills)
              </span>
              <span className="muted">{t.spendCount + t.cardBillsCount} transactions</span>
            </div>
            <div>
              <span className="muted">Net saved</span>
              <b className={net >= 0 ? 'credit' : 'debit'}>{inr(net)}</b>
              <span className="muted">{t.incomePaise > 0 ? `${pct(net, t.incomePaise).toFixed(1)}% of income` : '—'}</span>
            </div>
            <div title="Money moved into investments minus redemptions in this period, plus interest credited inside PPF accounts">
              <span className="muted">Net invested</span>
              <b>{inr(netInvested)}</b>
              <span className="muted">
                {inr(t.investedPaise)} in · {inr(t.redeemedPaise)} out{t.ppfInterestPaise > 0 ? ` · ${inr(t.ppfInterestPaise)} PPF interest` : ''}
              </span>
            </div>
            {t.familyPaise !== 0 && (
              <div title="Money sent to family, less money received back. Not counted as an investment or as spend">
                <span className="muted">Sent to family (net)</span>
                <b>{inr(t.familyPaise)}</b>
              </div>
            )}
            {(t.returnsPaise !== 0 || t.ppfInterestPaise > 0) && (
              <div title="Dividends, interest and gains on redemptions; PPF interest stays in the PPF account">
                <span className="muted">Investment returns</span>
                <b className="credit">{inr(t.returnsPaise + (t.ppfInterestPaise ?? 0))}</b>
                {t.returnsPaise !== 0 && <span className="muted">{inr(t.returnsPaise)} of this is in Income</span>}
                {t.ppfInterestPaise > 0 && <span className="muted">incl. {inr(t.ppfInterestPaise)} PPF interest</span>}
              </div>
            )}
          </div>
          <p className="muted">
            Same definitions as Money flow: spend is net of refunds and excludes investments, money sent to family and self transfers. Credit-card bill payments
            with no card statement are added to spend, as in Money flow. Click any row to see its transactions.
          </p>

          {months.length > 1 && (
            <>
              <h2>Month by month</h2>
              <table>
                <thead>
                  <tr>
                    <th>Month</th>
                    <th className="num">Income</th>
                    <th className="num">Spend</th>
                    <th className="num">Card bills</th>
                    <th className="num">Overall spend</th>
                    <th className="num">Net</th>
                    <th className="num">Saved</th>
                    <th style={{ width: '30%' }}>Income vs spend</th>
                  </tr>
                </thead>
                <tbody>
                  {months.map((m) => {
                    const mSpend = m.spendPaise + m.cardBillsPaise
                    const mNet = m.incomePaise - mSpend
                    const openHere = drill?.month === m.month
                    return (
                      <Fragment key={m.month}>
                        <tr>
                          <td>{monthLabel(m.month)}</td>
                          <td
                            className="num credit"
                            style={{ cursor: 'pointer' }}
                            title="Show income transactions"
                            onClick={() => openDrill({ kind: 'income', month: m.month, label: `Income · ${monthLabel(m.month)}` })}
                          >
                            <span className="muted">{isOpen({ kind: 'income', month: m.month }) ? '▾' : '▸'}</span> {inr(m.incomePaise)}
                          </td>
                          <td
                            className="num debit"
                            style={{ cursor: 'pointer' }}
                            title="Show spend transactions"
                            onClick={() => openDrill({ kind: 'spend', month: m.month, label: `Spend · ${monthLabel(m.month)}` })}
                          >
                            <span className="muted">{isOpen({ kind: 'spend', month: m.month }) ? '▾' : '▸'}</span> {inr(m.spendPaise)}
                          </td>
                          <td
                            className="num debit"
                            style={{ cursor: 'pointer' }}
                            title="Show credit-card bill payments"
                            onClick={() => openDrill({ kind: 'cardBills', month: m.month, label: `Credit-card bills · ${monthLabel(m.month)}` })}
                          >
                            <span className="muted">{isOpen({ kind: 'cardBills', month: m.month }) ? '▾' : '▸'}</span> {inr(m.cardBillsPaise)}
                          </td>
                          <td className="num debit">
                            <strong>{inr(mSpend)}</strong>
                            <div className="muted" style={{ fontSize: '0.85em' }}>
                              ({inr(m.spendPaise)} + {inr(m.cardBillsPaise)})
                            </div>
                          </td>
                          <td className={'num ' + (mNet >= 0 ? 'credit' : 'debit')}>{inr(mNet)}</td>
                          <td className="num">{m.incomePaise > 0 ? pct(mNet, m.incomePaise).toFixed(0) + '%' : '—'}</td>
                          <td>
                            <div className="bar income" style={{ width: `${pct(m.incomePaise, maxMonth)}%` }} />
                            <div className="bar spend" style={{ width: `${pct(mSpend, maxMonth)}%`, marginTop: 2 }} />
                          </td>
                        </tr>
                        {openHere && drillPanel(8)}
                      </Fragment>
                    )
                  })}
                  <tr>
                    <td>
                      <strong>Total</strong>
                    </td>
                    <td className="num credit">
                      <strong>{inr(t.incomePaise)}</strong>
                    </td>
                    <td className="num debit">
                      <strong>{inr(t.spendPaise)}</strong>
                    </td>
                    <td className="num debit">
                      <strong>{inr(t.cardBillsPaise)}</strong>
                    </td>
                    <td className="num debit">
                      <strong>{inr(totalSpend)}</strong>
                      <div className="muted" style={{ fontSize: '0.85em' }}>
                        ({inr(t.spendPaise)} + {inr(t.cardBillsPaise)})
                      </div>
                    </td>
                    <td className={'num ' + (net >= 0 ? 'credit' : 'debit')}>
                      <strong>{inr(net)}</strong>
                    </td>
                    <td className="num">
                      <strong>{t.incomePaise > 0 ? pct(net, t.incomePaise).toFixed(0) + '%' : '—'}</strong>
                    </td>
                    <td />
                  </tr>
                </tbody>
              </table>
            </>
          )}

          <h2>Spend by category</h2>
          <p>
            <span className="muted">Overall spend</span> <b className="debit">{inr(totalSpend)}</b>{' '}
            <span className="muted">
              ({inr(t.spendPaise)} spend + {inr(t.cardBillsPaise)} credit-card bills)
            </span>
          </p>
          {categoryTable('spend', data.spendByCategory, totalSpend, t)}

          <h2>Income by category</h2>
          {categoryTable('income', data.incomeByCategory, t.incomePaise, t)}
        </>
      )}
    </>
  )
}
