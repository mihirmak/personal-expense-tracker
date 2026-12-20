import { useState } from 'react'
import { Link } from 'react-router-dom'
import { api, inr, json, setUserId, useApi, errMsg } from '../api'
import type { Account } from '../types'

export default function Accounts() {
  const { data, error, reload } = useApi<Account[]>('/accounts')
  const [f, setF] = useState({ institution: '', displayName: '', last4: '', kind: 'savings' })
  const [err, setErr] = useState<string | null>(null)

  const add = async () => {
    try {
      await api('/accounts', json('POST', f))
      setF({ institution: '', displayName: '', last4: '', kind: 'savings' })
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  return (
    <>
      <h1>Accounts</h1>
      {(error || err) && <div className="error">{error || err}</div>}
      {data && data.length === 0 && (
        <section className="onboarding" aria-label="Getting started">
          <h2>Getting started</h2>
          <ol>
            <li>Add the account a statement belongs to (a savings account or a credit card) using the form below.</li>
            <li>
              Open <Link to="/import">the Import page</Link>, choose the statement file you downloaded from your bank and check the preview.
            </li>
            <li>Commit it. Importing the same file twice never adds anything, and a committed import can be undone.</li>
            <li>
              Then look at <Link to="/money-flow">the Money flow page</Link> for the monthly picture and <Link to="/transactions">the Transactions page</Link>{' '}
              for anything flagged for review.
            </li>
          </ol>
          <p>
            <button
              type="button"
              onClick={async () => {
                try {
                  const u = await api<{ id: number }>('/users/demo', json('POST', {}))
                  setUserId(u.id)
                  window.location.reload()
                } catch (e) {
                  setErr(errMsg(e))
                }
              }}
            >
              Try it with sample data
            </button>{' '}
            <span className="muted">Creates a separate demo user; nothing of yours is touched.</span>
          </p>
          <p className="muted">
            Using a family member's data? Use <strong>+ User</strong> in the top bar first, and enter the name their bank prints on statements so transfers
            between own accounts are recognised.
          </p>
        </section>
      )}
      <table>
        <thead>
          <tr>
            <th>Account</th>
            <th>Type</th>
            <th>Ends with</th>
            <th className="num">Balance (card: negative = owed at last statement)</th>
            <th>Last statement imported up to</th>
            <th>
              <span className="sr-only">Actions</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {data?.map((a) => (
            <tr key={a.id}>
              <td>{a.displayName}</td>
              <td>{a.kind}</td>
              <td>{a.last4 ? '••' + a.last4 : ''}</td>
              <td className="num">{inr(a.balancePaise)}</td>
              <td>{a.lastStatementTo ?? <span className="muted">none yet</span>}</td>
              <td>{(a.kind === 'savings' || a.kind === 'credit_card') && <Link to={`/import?accountId=${a.id}`}>Import statement</Link>}</td>
            </tr>
          ))}
        </tbody>
      </table>
      <h2>Add account</h2>
      <div className="row">
        <label>
          Institution
          <input value={f.institution} onChange={(e) => setF({ ...f, institution: e.target.value })} />
        </label>
        <label>
          Name
          <input value={f.displayName} onChange={(e) => setF({ ...f, displayName: e.target.value })} />
        </label>
        <label>
          Last 4 digits
          <input value={f.last4} maxLength={4} onChange={(e) => setF({ ...f, last4: e.target.value })} />
        </label>
        <label>
          Type
          <select value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}>
            <option value="savings">Savings</option>
            <option value="credit_card">Credit card</option>
          </select>
        </label>
        <button onClick={add}>Add</button>
      </div>
    </>
  )
}
