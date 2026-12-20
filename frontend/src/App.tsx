import { useState } from 'react'
import { NavLink, Navigate, Route, Routes } from 'react-router-dom'
import { api, getUserId, setUserId, useApi } from './api'
import type { AppUser } from './types'
import Accounts from './pages/Accounts'
import Import from './pages/Import'
import Transactions from './pages/Transactions'
import Investments from './pages/Investments'
import MoneyFlow from './pages/MoneyFlow'
import Reports from './pages/Reports'
import Bills from './pages/Bills'
import Cards from './pages/Cards'
import Categories from './pages/Categories'
import { AddUserForm, StatusBar } from './components'

export default function App() {
  const [msg, setMsg] = useState<string | null>(null)
  const users = useApi<AppUser[]>('/users')
  const switchUser = (id: string) => {
    setUserId(id)
    window.location.href = '/accounts'
  } // full reload: every page refetches as the new user
  const [adding, setAdding] = useState(false)
  const backup = () =>
    api<{ path: string }>('/backup', { method: 'POST' })
      .then((r) => setMsg('Backup written to ' + r.path))
      .catch((e) => setMsg(e.message))
  return (
    <>
      <nav>
        <NavLink to="/accounts">Accounts</NavLink>
        <NavLink to="/import">Import</NavLink>
        <NavLink to="/transactions">Transactions</NavLink>
        <NavLink to="/investments">Investments</NavLink>
        <NavLink to="/money-flow">Money flow</NavLink>
        <NavLink to="/reports">Reports</NavLink>
        <NavLink to="/bills">Bills</NavLink>
        <NavLink to="/cards">Cards</NavLink>
        <NavLink to="/categories">Categories</NavLink>
        <span className="spacer" />
        <select value={getUserId()} onChange={(e) => switchUser(e.target.value)} title="Switch user" aria-label="Switch user">
          {users.data?.map((u) => (
            <option key={u.id} value={u.id}>
              {u.name}
            </option>
          ))}
        </select>
        <button className="secondary" onClick={() => setAdding((v) => !v)} aria-expanded={adding}>
          + User
        </button>
        <button className="secondary" onClick={backup}>
          Backup
        </button>
      </nav>
      <main>
        {adding && <AddUserForm onCreated={(id) => switchUser(String(id))} onError={setMsg} onCancel={() => setAdding(false)} />}
        <StatusBar />
        {msg && (
          <div className="muted" style={{ marginBottom: 10 }}>
            {msg}
          </div>
        )}
        <Routes>
          <Route path="/" element={<Navigate to="/accounts" replace />} />
          <Route path="/accounts" element={<Accounts />} />
          <Route path="/import" element={<Import />} />
          <Route path="/transactions" element={<Transactions />} />
          <Route path="/investments" element={<Investments />} />
          <Route path="/money-flow" element={<MoneyFlow />} />
          <Route path="/reports" element={<Reports />} />
          <Route path="/bills" element={<Bills />} />
          <Route path="/cards" element={<Cards />} />
          <Route path="/categories" element={<Categories />} />
        </Routes>
      </main>
    </>
  )
}
