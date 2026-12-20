import { useState } from 'react'
import { api, errMsg, json, useApi } from '../api'
import { useConfirm } from '../components'
import type { Category } from '../types'

/** Shared categories are read-only; the ones you add are yours alone (G-DATA-09). */
export default function Categories() {
  const { data, error, reload } = useApi<Category[]>('/categories')
  const [name, setName] = useState('')
  const [kind, setKind] = useState('expense')
  const [err, setErr] = useState<string | null>(null)
  const confirm = useConfirm()

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn()
      setErr(null)
      reload()
    } catch (e) {
      setErr(errMsg(e))
    }
  }
  const add = () =>
    run(async () => {
      await api('/categories', json('POST', { name, kind }))
      setName('')
    })
  return (
    <>
      <h1>Categories</h1>
      {(error || err) && <div className="error">{error || err}</div>}
      <p className="muted">
        The shared categories come with the app. Add your own below; you can rename or delete only those, and only when nothing uses them.
      </p>
      <div className="row">
        <label>
          New category
          <input value={name} maxLength={40} onChange={(e) => setName(e.target.value)} />
        </label>
        <label>
          Kind
          <select value={kind} onChange={(e) => setKind(e.target.value)}>
            <option value="expense">Expense</option>
            <option value="income">Income</option>
            <option value="other">Other</option>
          </select>
        </label>
        <button disabled={!name.trim()} onClick={add}>
          Add
        </button>
      </div>
      <table>
        <thead>
          <tr>
            <th>Name</th>
            <th>Kind</th>
            <th>Whose</th>
            <th>
              <span className="sr-only">Actions</span>
            </th>
          </tr>
        </thead>
        <tbody>
          {data?.map((c) => (
            <CategoryRow
              key={c.id}
              c={c}
              onRename={(n) => run(() => api(`/categories/${c.id}`, json('PATCH', { name: n })))}
              onDelete={async () => {
                if (await confirm(`Delete “${c.name}”? It must not be used by any transaction or rule.`, 'Delete'))
                  run(() => api(`/categories/${c.id}`, { method: 'DELETE' }))
              }}
            />
          ))}
        </tbody>
      </table>
    </>
  )
}

function CategoryRow({ c, onRename, onDelete }: { c: Category; onRename: (n: string) => void; onDelete: () => void }) {
  const [editing, setEditing] = useState(false)
  const [n, setN] = useState(c.name)
  const mine = c.mine
  return (
    <tr>
      <td>{editing ? <input aria-label={`New name for ${c.name}`} value={n} maxLength={40} onChange={(e) => setN(e.target.value)} /> : c.name}</td>
      <td>{c.kind}</td>
      <td>{mine ? 'Yours' : 'Shared'}</td>
      <td>
        {mine &&
          (editing ? (
            <>
              <button
                onClick={() => {
                  onRename(n)
                  setEditing(false)
                }}
              >
                Save
              </button>{' '}
              <button className="secondary" onClick={() => setEditing(false)}>
                Cancel
              </button>
            </>
          ) : (
            <>
              <button className="secondary" onClick={() => setEditing(true)}>
                Rename
              </button>{' '}
              <button className="secondary" onClick={onDelete}>
                Delete
              </button>
            </>
          ))}
      </td>
    </tr>
  )
}
