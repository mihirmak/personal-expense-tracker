import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import MoneyFlow from './MoneyFlow'
import type { FlowTransaction, MoneyFlowMonth } from '../types'

const month: MoneyFlowMonth = {
  month: '2026-05',
  incomePaise: 10000000,
  spendPaise: 2700000,
  cardSpendPaise: 700000,
  investedPaise: 5000000,
  cardInvestedPaise: 0,
  redeemedPaise: 6000000,
  returnsPaise: 0,
  familyPaise: 300000,
  cardBillsPaise: 2000000,
  cardBillsCoveredPaise: 0,
  selfOutPaise: 1000000,
  selfInPaise: 1000000,
  ppfInterestPaise: 0,
  totalCount: 11,
  countedCount: 11,
}
const spendRow: FlowTransaction = {
  id: 42,
  txnDate: '2026-05-10',
  account: 'HDFC',
  txnType: 'expense',
  direction: 'debit',
  amountPaise: 2500000,
  uncoveredPaise: 2500000,
  netPaise: 2500000,
  description: 'Groceries',
  category: 'Food',
  investment: null,
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      const body = url.endsWith('/money-flow') ? [month] : url.endsWith('/sanity') ? [] : url.includes('/money-flow/2026-05/spend') ? [spendRow] : []
      return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }))
    }),
  )
})
afterEach(() => {
  vi.unstubAllGlobals()
})

it('shows the month and opens the transactions behind a number with the keyboard', async () => {
  render(<MoneyFlow />)
  const cells = await screen.findAllByTitle('Show the transactions behind this amount')
  expect(cells[0]).toHaveTextContent('₹1,00,000.00') // income

  // the second clickable amount is "Total spend": focus it and open it with Enter
  cells[1].focus()
  await userEvent.keyboard('{Enter}')
  await waitFor(() => expect(screen.getByText('Groceries')).toBeInTheDocument())
  expect(vi.mocked(fetch).mock.calls.some(([u]) => String(u).endsWith('/money-flow/2026-05/spend'))).toBe(true)
})
