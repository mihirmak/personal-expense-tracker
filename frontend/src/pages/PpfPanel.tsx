import { Fragment, useState } from 'react'
import { Link } from 'react-router-dom'
import { api, inr, json, useApi, errMsg } from '../api'
import type { InvestmentRow, PpfData } from '../types'

const pct = (bps: number | null | undefined) => (bps == null ? '—' : (bps / 100).toFixed(2) + '%')
const MONTHS = ['Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec', 'Jan', 'Feb', 'Mar']
const KIND: Record<string, string> = { deposit: 'Deposit', interest: 'Interest', withdrawal: 'Withdrawal', loan: 'Loan', loan_repayment: 'Loan repayment' }

const STATUS: Record<string, { label: string; cls: string; help: string }> = {
  matched: { label: '✓ Matched', cls: 'ok', help: 'Bank row found and linked to this PPF holding' },
  needs_link: { label: 'Found, not linked', cls: 'review', help: 'The bank row is there but is not counted as a PPF investment yet' },
  choose: { label: 'Pick the bank row', cls: 'review', help: 'More than one bank row fits, or you unlinked the automatic match' },
  no_bank_row: { label: 'No bank row', cls: 'bad', help: 'The paying account’s statement for that date is imported, but no matching debit was found' },
  bank_not_imported: { label: 'Bank statement not imported', cls: 'muted', help: 'No imported bank statement covers that date for the paying account' },
  after_statement: { label: 'After the latest PPF statement', cls: 'muted', help: 'Should appear in the next PPF statement; counted as invested meanwhile' },
  no_ppf_row: { label: 'Not in PPF statement', cls: 'bad', help: 'Linked to this PPF holding in your bank data, but the PPF statement has no matching credit' },
}
const ATTENTION = ['needs_link', 'choose', 'no_bank_row', 'no_ppf_row']

function Status({ s }: { s: string }) {
  const x = STATUS[s] ?? { label: s, cls: '', help: '' }
  return (
    <span className={x.cls === 'review' ? 'badge review' : x.cls} title={x.help}>
      {x.label}
    </span>
  )
}

function CountAsPpf({ txnId, txnType, onCount }: { txnId: number; txnType: string; onCount: (txnId: number, txnType: string) => void }) {
  return (
    <button onClick={() => onCount(txnId, txnType)} title={`Set #${txnId} to ${txnType} on this holding`}>
      Count as PPF
    </button>
  )
}

const yearsLeft = (to: string) => {
  const ms = new Date(to).getTime() - Date.now()
  return ms > 0 ? (ms / (365.25 * 864e5)).toFixed(1) + ' years left' : 'matured'
}

/** PPF holding with an imported statement: balance, financial years, interest check, late deposits and reconciliation. */
export default function PpfPanel({ h, onChange, setErr }: { h: Pick<InvestmentRow, 'id'>; onChange: () => void; setErr: (s: string | null) => void }) {
  const { data, error, reload } = useApi<PpfData>(`/investments/${h.id}/ppf`)
  const [onlyAttention, setOnlyAttention] = useState(false)
  const [showLedger, setShowLedger] = useState(false)
  const [byId, setById] = useState<Record<number, string>>({})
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
  const link = (entryId: number, txnId: number | string) => act(api(`/ppf-entries/${entryId}/match`, json('PUT', { txnId })))
  const unlink = (entryId: number) => act(api(`/ppf-entries/${entryId}/match`, { method: 'DELETE' }))
  const auto = (entryId: number) => act(api(`/ppf-entries/${entryId}/auto-match`, { method: 'POST' }))
  const countAsPpf = (txnId: number, txnType: string) => act(api('/transactions/link-investment', json('POST', { ids: [txnId], investmentId: h.id, txnType })))

  if (error) return <div className="error">{error}</div>
  if (!data) return <p className="muted">Loading PPF details…</p>
  if (!data.hasLedger)
    return (
      <p className="muted">
        Import this account’s PPF statement (SBI → PPF account → statement, Excel) on the <Link to="/import">Import</Link> page to see interest by year,
        late-deposit checks and reconciliation with your savings account.
      </p>
    )

  const s = data.summary
  const cy = s.currentYear
  const moves = data.ledger.filter((e) => e.kind !== 'interest')
  const shown = [...moves].reverse().filter((e) => !onlyAttention || ATTENTION.includes(e.status ?? ''))
  const bankOnly = data.bankOnly.filter((b) => !onlyAttention || ATTENTION.includes(b.status))
  const attention = ATTENTION.reduce((a, k) => a + (data.counts[k] ?? 0), 0)

  return (
    <>
      <h2>PPF account</h2>
      <div className="totals">
        <div>
          Balance<b>{inr(s.balancePaise)}</b>
          <span className="muted">as of {data.asOf}</span>
        </div>
        <div>
          Deposited<b>{inr(s.depositedPaise)}</b>
          {s.withdrawnPaise > 0 && <span className="muted">{inr(s.withdrawnPaise)} withdrawn</span>}
        </div>
        <div>
          Interest earned<b className="credit">{inr(s.interestPaise)}</b>
          <span className="muted">rate now {pct(data.interestRateBps)}</span>
        </div>
        <div title="Annualised return on your deposits (XIRR), up to the statement date">
          Effective return<b>{s.xirrPercent != null ? s.xirrPercent.toFixed(2) + '% p.a.' : '—'}</b>
        </div>
        <div>
          Opened {s.openDate}
          <b>Matures {s.maturityDate}</b>
          <span className="muted">{yearsLeft(s.maturityDate)}</span>
        </div>
      </div>

      {cy && (
        <div className="card">
          <b>FY {cy.fy} so far:</b> {inr(cy.accruedPaise)} interest earned{cy.monthsElapsed > 0 ? ` (${MONTHS[0]}–${MONTHS[cy.monthsElapsed - 1]})` : ''}, about{' '}
          <b>{inr(cy.projectedPaise)}</b> for the full year if the balance and rate stay the same. It is credited on 31 March.
          <div className="muted" style={{ marginTop: 4 }}>
            Deposited {inr(cy.depositsPaise)} this year ·{' '}
            {cy.limitLeftPaise > 0 ? (
              <>{inr(cy.limitLeftPaise)} of the ₹1,50,000 limit left (deposit by the 5th to earn that month’s interest)</>
            ) : (
              'yearly ₹1,50,000 limit used'
            )}
          </div>
        </div>
      )}

      <h2>By financial year</h2>
      <table>
        <thead>
          <tr>
            <th>FY</th>
            <th className="num">Opening</th>
            <th className="num">Deposits</th>
            <th className="num">Interest credited</th>
            <th className="num" title={`Interest the PPF rule gives at ${pct(data.interestRateBps)}: lowest balance between the 5th and month end, each month`}>
              Expected at {pct(data.interestRateBps)}
            </th>
            <th className="num" title="The rate the credited interest works out to">
              Rate earned
            </th>
            <th className="num">Closing</th>
            <th className="num">Limit left</th>
            <th className="num" title="One month's interest lost on each deposit made after the 5th">
              Lost to late deposits
            </th>
          </tr>
        </thead>
        <tbody>
          {[...s.years].reverse().map((y) => {
            const diff = y.expectedInterestPaise != null ? y.interestPaise - y.expectedInterestPaise : null
            return (
              <tr key={y.fy}>
                <td>
                  {y.fy}
                  {!y.complete && <span className="muted"> · in progress</span>}
                </td>
                <td className="num">{inr(y.openingPaise)}</td>
                <td className="num">{inr(y.depositsPaise)}</td>
                <td className="num credit">{y.complete ? inr(y.interestPaise) : <span className="muted">31 Mar</span>}</td>
                <td className="num">
                  {y.expectedInterestPaise == null ? (
                    <span className="muted">—</span>
                  ) : diff === 0 ? (
                    <span className="ok" title="Credited interest matches the rule exactly">
                      ✓ {inr(y.expectedInterestPaise)}
                    </span>
                  ) : (
                    <span className="bad" title="The rate may have been different that year; check 'Rate earned'">
                      {inr(y.expectedInterestPaise)} ({diff! > 0 ? '+' : ''}
                      {inr(diff)})
                    </span>
                  )}
                </td>
                <td className="num">{y.complete ? pct(y.impliedRateBps) : '—'}</td>
                <td className="num">{inr(y.closingPaise)}</td>
                <td className="num">{y.limitLeftPaise > 0 ? inr(y.limitLeftPaise) : <span className="muted">fully used</span>}</td>
                <td className="num">
                  {y.lostToLateDepositsPaise > 0 ? <span className="debit">{inr(y.lostToLateDepositsPaise)}</span> : <span className="muted">—</span>}
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
      {s.lateDeposits.length > 0 && (
        <p className="muted">
          Deposits after the 5th of the month miss that month’s interest:{' '}
          {s.lateDeposits.map((l) => `${l.date} ${inr(l.amountPaise)} (−${inr(l.lostPaise)})`).join(' · ')}. Total lost {inr(s.lostToLateDepositsPaise)}.
        </p>
      )}

      <h2>Reconciliation with your bank accounts</h2>
      <div className="row">
        {Object.entries(data.counts).map(([k, n]) => (
          <span key={k}>
            <Status s={k} /> {n as number}
          </span>
        ))}
        <label style={{ flexDirection: 'row', alignItems: 'center' }}>
          <input type="checkbox" checked={onlyAttention} onChange={(e) => setOnlyAttention(e.target.checked)} /> Only items needing attention ({attention})
        </label>
      </div>
      <table>
        <thead>
          <tr>
            <th>PPF date</th>
            <th>Type</th>
            <th className="num">Amount</th>
            <th>Paid from (PPF statement)</th>
            <th>Bank side</th>
            <th>Status</th>
            <th>
              <span className="sr-only">Actions</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {shown.map((e) => (
            <tr key={e.id}>
              <td>{e.date}</td>
              <td>{KIND[e.kind] ?? e.kind}</td>
              <td className="num">{inr(e.amountPaise)}</td>
              <td className="muted">{[e.sourceChannel, e.sourceBank, e.sourceAccountLast4 && '••' + e.sourceAccountLast4].filter(Boolean).join(' · ')}</td>
              <td>
                {e.bankTxn && (
                  <>
                    <Link to={`/transactions?id=${e.bankTxn.id}`}>#{e.bankTxn.id}</Link> {e.bankTxn.txnDate} · {e.bankTxn.account}
                    <div className="muted">
                      {e.bankTxn.description} · {e.bankTxn.txnType}
                      {e.matchMethod && ` · matched by ${e.matchMethod === 'ref' ? 'reference' : e.matchMethod === 'manual' ? 'you' : 'amount & date'}`}
                    </div>
                  </>
                )}
                {e.candidates &&
                  e.candidates.map((c) => (
                    <div key={c.id} style={{ marginBottom: 4 }}>
                      <button className="secondary" onClick={() => link(e.id, c.id)}>
                        Use #{c.id}
                      </button>{' '}
                      {c.txnDate} · {c.account} · {c.txnType}
                      <span className="muted">
                        {' '}
                        {c.description}
                        {c.refMatch ? ' · same reference' : ''}
                        {c.daysApart ? ` · ${c.daysApart} day${c.daysApart > 1 ? 's' : ''} apart` : ''}
                      </span>
                    </div>
                  ))}
                {['no_bank_row', 'bank_not_imported', 'choose'].includes(e.status ?? '') && (
                  <span style={{ display: 'inline-flex', gap: 4 }}>
                    <input placeholder="Txn ID" style={{ width: 80 }} value={byId[e.id] ?? ''} onChange={(x) => setById({ ...byId, [e.id]: x.target.value })} />
                    <button className="secondary" disabled={!byId[e.id]} onClick={() => link(e.id, byId[e.id])}>
                      Link
                    </button>
                  </span>
                )}
              </td>
              <td>
                <Status s={e.status ?? ''} />
              </td>
              <td style={{ whiteSpace: 'nowrap' }}>
                {e.status === 'needs_link' && e.bankTxn && e.expectTxnType && (
                  <CountAsPpf txnId={e.bankTxn.id} txnType={e.expectTxnType} onCount={countAsPpf} />
                )}
                {e.bankTxn && (
                  <>
                    {' '}
                    <button className="secondary" onClick={() => unlink(e.id)}>
                      Unlink
                    </button>
                  </>
                )}
                {e.matchLocked && !e.bankTxn && (
                  <button className="secondary" onClick={() => auto(e.id)} title="Let automatic matching pick the bank row again">
                    Automatic
                  </button>
                )}
              </td>
            </tr>
          ))}
          {shown.length === 0 && (
            <tr>
              <td colSpan={7} className="muted">
                Nothing needs attention.
              </td>
            </tr>
          )}
        </tbody>
      </table>
      {bankOnly.length > 0 && (
        <>
          <h2>Bank rows on this holding with no PPF row</h2>
          <table>
            <thead>
              <tr>
                <th>ID</th>
                <th>Date</th>
                <th>Account</th>
                <th>Description</th>
                <th>Type</th>
                <th className="num">Amount</th>
                <th>Status</th>
              </tr>
            </thead>
            <tbody>
              {bankOnly.map((b) => (
                <tr key={b.id}>
                  <td>
                    <Link to={`/transactions?id=${b.id}`}>#{b.id}</Link>
                  </td>
                  <td>{b.txnDate}</td>
                  <td>{b.account}</td>
                  <td>{b.description}</td>
                  <td>{b.txnType}</td>
                  <td className={'num ' + b.direction}>
                    {b.direction === 'debit' ? '-' : '+'}
                    {inr(b.amountPaise)}
                  </td>
                  <td>
                    <Status s={b.status} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}

      <h2>
        <button className="secondary" onClick={() => setShowLedger(!showLedger)}>
          {showLedger ? '▾ Hide' : '▸ Show'} full PPF ledger ({data.ledger.length} rows)
        </button>
      </h2>
      {showLedger && (
        <table>
          <thead>
            <tr>
              <th>Date</th>
              <th>Type</th>
              <th>Narration</th>
              <th className="num">Amount</th>
              <th className="num">Balance</th>
            </tr>
          </thead>
          <tbody>
            {[...data.ledger].reverse().map((e) => (
              <Fragment key={e.id}>
                <tr>
                  <td>{e.date}</td>
                  <td>{KIND[e.kind] ?? e.kind}</td>
                  <td className="muted">{e.description}</td>
                  <td className={'num ' + e.direction}>
                    {e.direction === 'debit' ? '-' : '+'}
                    {inr(e.amountPaise)}
                  </td>
                  <td className="num">{inr(e.balanceAfterPaise)}</td>
                </tr>
              </Fragment>
            ))}
          </tbody>
        </table>
      )}
    </>
  )
}
