import { useEffect, useState } from 'react'
import { api, inr, json, useApi, errMsg } from '../api'
import type { RedemptionDetail, RedemptionEntry, RedemptionPair, RedemptionRow } from '../types'

/** Pairing each redemption of a holding with the investment entries it repays. What comes on top of that is returns. */
export default function Redemptions({ holdingId, reloadKey, onChange }: { holdingId: number; reloadKey: unknown; onChange: () => void }) {
  const list = useApi<RedemptionRow[]>(`/investments/${holdingId}/redemptions`)
  // the holding's transactions changed (linked, retyped): fetch again
  useEffect(list.reload, [reloadKey]) // eslint-disable-line react-hooks/exhaustive-deps
  const [edit, setEdit] = useState<RedemptionDetail | null>(null)
  const [picked, setPicked] = useState<Record<string, string>>({})
  const [err, setErr] = useState<string | null>(null)
  if (list.error) return <div className="error">{list.error}</div>
  if (!list.data?.length) return null

  const open = async (id: number) => {
    setErr(null)
    try {
      const r = await api<RedemptionDetail>('/redemptions/' + id)
      setPicked(Object.fromEntries(r.pairs.map((p: RedemptionPair) => [String(p.investmentTxnId), String(p.principalPaise / 100)])))
      setEdit(r)
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const done = async (call: Promise<unknown>) => {
    try {
      await call
      setEdit(null)
      setErr(null)
      list.reload()
      onChange()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const paise = (v: string) => Math.round(Number(v) * 100) || 0
  const total = Object.values(picked).reduce((a, v) => a + paise(v), 0)
  // an investment made after the money arrived: the money was an advance, so nothing of it is a return
  const later = (e: RedemptionEntry) => e.txnId != null && e.date != null && !!edit && e.date > edit.txnDate
  const advance = !!edit?.entries.some((e) => String(e.txnId) in picked && later(e))
  const toggle = (key: string, remaining: number, isLater: boolean) => {
    const next = { ...picked }
    if (key in next) delete next[key]
    else {
      const left = Math.max((edit?.amountPaise ?? 0) - total, 0)
      const amount = Math.min(remaining, isLater || advance ? left : left || remaining)
      next[key] = amount ? String(amount / 100) : ''
    }
    setPicked(next)
  }
  const save = () =>
    edit &&
    done(
      api(
        `/redemptions/${edit.id}/pairs`,
        json('PUT', {
          pairs: Object.entries(picked).map(([k, principal]) => ({ investmentTxnId: k === 'null' ? null : Number(k), principal })),
        }),
      ),
    )

  return (
    <>
      <h2>Redemptions</h2>
      {err && <div className="error">{err}</div>}
      <table>
        <thead>
          <tr>
            <th>ID</th>
            <th>Date</th>
            <th>Description</th>
            <th className="num">Received</th>
            <th>Repays</th>
            <th className="num">Principal</th>
            <th className="num">Returns</th>
            <th />
          </tr>
        </thead>
        <tbody>
          {list.data.map((r) => (
            <tr key={r.id}>
              <td className="muted">#{r.id}</td>
              <td>{r.txnDate}</td>
              <td>{r.description}</td>
              <td className="num">{inr(r.amountPaise)}</td>
              <td>
                {r.paired ? (
                  r.pairs.map((p) => (p.investmentTxnId == null ? 'Opening balance' : `#${p.investmentTxnId} (${p.txnDate})`)).join(', ')
                ) : (
                  <span className="bad">Not paired</span>
                )}
              </td>
              <td className="num">{r.paired ? inr(r.principalPaise) : '—'}</td>
              <td className="num credit">{r.paired ? inr(r.returnsPaise) : '—'}</td>
              <td>
                <button className="secondary" onClick={() => open(r.id)}>
                  {r.paired ? 'Change' : 'Pair'}
                </button>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      {edit && (
        <div className="card" style={{ marginTop: 8 }}>
          <p>
            Which investment does the {inr(edit.amountPaise)} received on {edit.txnDate} repay?
          </p>
          {edit.entries.length === 0 && (
            <p className="muted">
              No investment in this holding has anything left to repay. Check that the payment is linked to this holding with type Investment, and is not
              already paired with another redemption. If this credit is only interest, change its type to Interest on the Transactions page.
            </p>
          )}
          <table>
            <thead>
              <tr>
                <th />
                <th>ID</th>
                <th>Date</th>
                <th>Description</th>
                <th className="num">Invested</th>
                <th className="num">Still invested</th>
                <th className="num">Principal repaid (₹)</th>
              </tr>
            </thead>
            <tbody>
              {edit.entries.map((e) => {
                const key = String(e.txnId)
                return (
                  <tr key={key}>
                    <td>
                      <input type="checkbox" checked={key in picked} onChange={() => toggle(key, e.remainingPaise, later(e))} />
                    </td>
                    <td className="muted">{e.txnId != null ? '#' + e.txnId : '—'}</td>
                    <td>
                      {e.date ?? '—'}
                      {later(e) && <span className="muted"> (later)</span>}
                    </td>
                    <td>{e.description}</td>
                    <td className="num">{inr(e.amountPaise)}</td>
                    <td className="num">{inr(e.remainingPaise)}</td>
                    <td className="num">
                      {key in picked && <input value={picked[key]} onChange={(ev) => setPicked({ ...picked, [key]: ev.target.value })} />}
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
          {total > 0 && (
            <p>
              Principal <b>{inr(total)}</b> · Returns <b>{inr(advance ? 0 : edit.amountPaise - total)}</b>
              {edit.amountPaise < total && <span className="bad"> {advance ? '(more than the amount received)' : '(a loss)'}</span>}
            </p>
          )}
          <p className="muted">If you got back less than you put in and nothing more is coming, set the principal to the full amount still invested.</p>
          <div className="row">
            <button onClick={save} disabled={Object.keys(picked).length === 0}>
              Save
            </button>
            {edit.paired && (
              <button className="secondary" onClick={() => done(api(`/redemptions/${edit.id}/pairs`, json('PUT', { pairs: [] })))}>
                Unpair
              </button>
            )}
            <button className="secondary" onClick={() => done(api(`/redemptions/${edit.id}/pairs`, { method: 'DELETE' }))}>
              Pair automatically
            </button>
            <button className="secondary" onClick={() => setEdit(null)}>
              Cancel
            </button>
          </div>
        </div>
      )}
    </>
  )
}
