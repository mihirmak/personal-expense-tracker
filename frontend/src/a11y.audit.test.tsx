import { render, screen, waitFor } from '@testing-library/react'
import axe from 'axe-core'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import App from './App'
import { ConfirmProvider } from './components'

/**
 * Automated accessibility audit: every page is rendered with realistic (small) data and checked with axe-core
 * (labels, names, roles, landmarks, ARIA validity, duplicate ids, table structure…).
 * Colour contrast is excluded because jsdom has no layout engine to compute it.
 */
const account = { id: 1, institution: 'HDFC', kind: 'savings', displayName: 'HDFC savings', last4: '1234', userId: 1 }
const bills = {
  today: '2026-12-19',
  lastDataDate: '2026-12-18',
  reviewCount: 0,
  receivers: [],
  bills: [],
  summary: { dueThisMonthPaise: 0, paidThisMonthPaise: 0, overdueCount: 0, overduePaise: 0, upcoming30Paise: 0 },
}
const emptyStates: Record<string, unknown> = {
  '/users': [{ id: 1, name: 'Asha' }],
  '/status': { ok: true, schemaVersion: 24, dbBytes: 1, lastBackup: null, accounts: [] },
  '/accounts': [account],
  '/categories': [
    { id: 1, name: 'Food', kind: 'expense', mine: false },
    { id: 30, name: 'Pets', kind: 'expense', mine: true },
  ],
  '/imports': [],
  '/investments': [],
  '/transactions': { total: 0, items: [], limit: 50, offset: 0 },
  '/money-flow': [],
  '/sanity': [],
  '/period-report/bounds': { min: '2026-01-01', max: '2026-12-31' },
  '/bills': bills,
  '/cards': [],
  '/card-payments/review': [],
}

let responses: Record<string, unknown> = {}
beforeEach(() => {
  responses = { ...emptyStates }
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      const path = url.replace(/^\/api/, '').split('?')[0]
      const body = responses[path] ?? []
      return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }))
    }),
  )
})
afterEach(() => vi.unstubAllGlobals())

const populated: Record<string, unknown> = {
  '/accounts': [
    { ...account, balancePaise: 123456, lastStatementTo: '2026-12-01' },
    { id: 2, institution: 'HDFC', kind: 'credit_card', displayName: 'HDFC Regalia', last4: '9876', balancePaise: -5000, lastStatementTo: null },
  ],
  '/transactions': {
    total: 2,
    flaggedCount: 0,
    items: [
      {
        id: 1,
        txnDate: '2026-12-10',
        account: 'HDFC savings',
        accountId: 1,
        direction: 'debit',
        amountPaise: 45000,
        txnType: 'expense',
        description: 'Swiggy',
        category: 'Food',
        categoryId: 1,
        needsReview: 0,
      },
      {
        id: 2,
        txnDate: '2026-12-11',
        account: 'HDFC savings',
        accountId: 1,
        direction: 'credit',
        amountPaise: 9000000,
        txnType: 'income',
        description: 'Salary',
        category: null,
        categoryId: null,
        needsReview: 1,
      },
    ],
  },
  '/money-flow': [
    {
      month: '2026-11',
      incomePaise: 9000000,
      spendPaise: 4000000,
      cardSpendPaise: 500000,
      investedPaise: 1000000,
      cardInvestedPaise: 0,
      redeemedPaise: 0,
      returnsPaise: 0,
      familyPaise: 0,
      cardBillsPaise: 500000,
      cardBillsCoveredPaise: 500000,
      selfOutPaise: 0,
      selfInPaise: 0,
      ppfInterestPaise: 0,
      totalCount: 10,
      countedCount: 8,
    },
  ],
  '/investments': [
    {
      id: 1,
      kind: 'fd',
      institution: 'HDFC',
      name: 'HDFC FD',
      refLast4: '1234',
      openedOn: '2025-01-01',
      interestRateBps: 700,
      maturityDate: '2027-01-01',
      maturityAmountPaise: 1100000,
      status: 'active',
      source: 'manual',
      hasLedger: 0,
      investedPaise: 1000000,
      returnsPaise: 0,
      redeemedPaise: 0,
      principalPaise: 0,
      startDate: '2025-01-01',
      latestValuePaise: null,
      latestValueDate: null,
      fullyRedeemed: 0,
      unpairedCount: 0,
    },
  ],
  '/imports': [
    {
      id: 1,
      kind: 'bank',
      account: 'HDFC savings',
      fileName: 'dec.xls',
      periodFrom: '2026-12-01',
      periodTo: '2026-12-31',
      rowsParsed: 10,
      rowsInserted: 9,
      rowsDuplicate: 1,
      status: 'committed',
    },
  ],
  '/bills': {
    ...bills,
    receivers: [{ id: 1, name: 'BESCOM', billCount: 1, hints: [] }],
    bills: [
      {
        id: 1,
        name: 'Electricity',
        receiverName: 'BESCOM',
        frequency: 'monthly',
        dueDay: 5,
        anchorMonth: null,
        dueMonthOffset: 0,
        expectedPaise: 150000,
        tolerancePct: 10,
        status: 'active',
        state: 'paid',
        lastPaid: { date: '2026-12-05', amountPaise: 150000 },
        nextDue: { dueDate: '2027-01-05' },
        missed: [],
        periods: [{ period: '2026-12', label: 'Dec', state: 'paid', dueDate: '2026-12-05', paidPaise: 150000 }],
        paymentsCount: 12,
      },
    ],
  },
  '/cards': [
    {
      id: 2,
      name: 'HDFC Regalia',
      last4: '9876',
      statements: [
        {
          statementId: 1,
          statementDate: '2026-12-01',
          dueDate: '2026-12-20',
          totalDuePaise: 500000,
          netChargesPaise: 500000,
          itemisedCount: 12,
          unpaidPaise: 500000,
          status: 'open',
          payments: [],
        },
      ],
    },
  ],
}

describe.each(['/accounts', '/transactions', '/investments', '/money-flow', '/bills', '/cards', '/import', '/categories'])(
  'accessibility of %s with data',
  (route) => {
    it('has no axe violations', async () => {
      Object.assign(responses, populated)
      const { container } = render(
        <MemoryRouter initialEntries={[route]}>
          <ConfirmProvider>
            <App />
          </ConfirmProvider>
        </MemoryRouter>,
      )
      await screen.findByRole('option', { name: 'Asha' })
      await new Promise((r) => setTimeout(r, 150))
      expect(container.querySelectorAll('table, td').length + container.querySelectorAll('input, select').length).toBeGreaterThan(0)
      const result = await axe.run(container, { rules: { 'color-contrast': { enabled: false }, region: { enabled: false } } })
      const report = result.violations.map((v) => `${v.id}: ${v.help}\n${v.nodes.map((n) => '   ' + n.html.slice(0, 160)).join('\n')}`).join('\n')
      expect(report).toBe('')
    })
  },
)

describe.each(['/accounts', '/import', '/transactions', '/investments', '/money-flow', '/reports', '/bills', '/cards', '/categories'])(
  'accessibility of %s',
  (route) => {
    it('has no axe violations', async () => {
      const { container } = render(
        <MemoryRouter initialEntries={[route]}>
          <ConfirmProvider>
            <App />
          </ConfirmProvider>
        </MemoryRouter>,
      )
      await screen.findByRole('option', { name: 'Asha' }) // the shell has loaded
      await waitFor(() => expect(container.querySelector('main')).not.toBeNull())
      await new Promise((r) => setTimeout(r, 50)) // let the page's own requests settle
      const result = await axe.run(container, { rules: { 'color-contrast': { enabled: false }, region: { enabled: false } } })
      const report = result.violations.map((v) => `${v.id}: ${v.help}\n${v.nodes.map((n) => '   ' + n.html.slice(0, 140)).join('\n')}`).join('\n')
      expect(report).toBe('')
    })
  },
)
