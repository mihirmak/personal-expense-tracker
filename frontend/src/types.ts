/**
 * Shapes of what the backend returns (the Java controllers still build these as maps; see gaps.md G-ARCH-02).
 * Money is always integer paise. Only the fields the UI reads are listed; add more as pages are typed.
 * Replace `any` by these when touching a page: `useApi<Account[]>('/accounts')`.
 */

import type { components } from './api-types.gen'

type Schemas = components['schemas']

export type TxnType = 'expense' | 'income' | 'refund' | 'self_transfer' | 'cc_payment' | 'investment' | 'investment_redemption' | 'fee' | 'interest'
export type AccountKind = 'savings' | 'cash' | 'credit_card'

export type AppUser = Schemas['UserView']

export interface Account {
  id: number
  institution: string
  kind: AccountKind
  displayName: string
  last4: string | null
  balancePaise: number | null
  lastStatementTo: string | null
}

export type Category = Schemas['Category']

/** One month of GET /api/money-flow (generated from the backend; see docs/openapi.json). */
export type MoneyFlowMonth = Schemas['MoneyFlowMonth']

/** A transaction behind one money-flow cell (GET /api/money-flow/{month}/{kind}). */
export type FlowTransaction = Schemas['FlowTransaction']

export interface TransactionList<T = Record<string, unknown>> {
  total: number
  flaggedCount: number
  items: T[]
}

/** A row of GET /api/backups. */
export type BackupInfo = Schemas['BackupInfo']

/** What undoing an import would remove (GET /api/imports/{id}/rollback-impact). */
export type RollbackImpact = Schemas['RollbackImpact']

export type StatusAccount = Schemas['AccountStatus']
export type StatusInfo = Schemas['StatusView']

// ---- Reports (GET /api/period-report)
export type PeriodTotals = Schemas['PeriodTotals']
export type PeriodMonth = Schemas['PeriodMonth']
export type CategoryTotal = Schemas['CategoryTotal']
export type PeriodReport = Schemas['PeriodReport']
export type DrillRow = Schemas['DrillRow']

// ---- Redemptions
export type RedemptionPair = Schemas['Pair']
export interface RedemptionRow {
  id: number
  txnDate: string
  description: string
  amountPaise: number
  paired: boolean
  pairs: RedemptionPair[]
  principalPaise?: number
  returnsPaise?: number
}
export interface RedemptionEntry {
  txnId: number | null
  date: string | null
  description: string
  amountPaise: number
  remainingPaise: number
}
export type RedemptionDetail = Schemas['RedemptionDetail']

// ---- PPF panel (GET /api/investments/{id}/ppf)
export interface PpfYear {
  fy: string
  complete: boolean
  openingPaise: number
  depositsPaise: number
  interestPaise: number
  expectedInterestPaise: number | null
  impliedRateBps: number | null
  closingPaise: number
  limitLeftPaise: number
  lostToLateDepositsPaise: number
}
export interface PpfCurrentYear {
  fy: string
  accruedPaise: number
  monthsElapsed: number
  projectedPaise: number
  depositsPaise: number
  limitLeftPaise: number
}
export interface PpfSummary {
  balancePaise: number
  depositedPaise: number
  withdrawnPaise: number
  interestPaise: number
  xirrPercent: number | null
  openDate: string
  maturityDate: string
  lostToLateDepositsPaise: number
  currentYear: PpfCurrentYear | null
  years: PpfYear[]
  lateDeposits: { date: string; amountPaise: number; lostPaise: number }[]
}
export type PpfBankTxn = Schemas['PpfBankTxn']
export type PpfCandidate = Schemas['PpfCandidate']
export type PpfLedgerEntry = Schemas['PpfLedgerRow']
export type PpfBankOnly = Schemas['PpfBankOnlyRow']
export interface PpfData {
  hasLedger: boolean
  asOf: string
  interestRateBps: number | null
  summary: PpfSummary
  ledger: PpfLedgerEntry[]
  bankOnly: PpfBankOnly[]
  counts: Record<string, number>
}

// ---- Investments
export type Valuation = Schemas['Valuation']
export type InvestmentRow = Schemas['Holding']
export type InvestmentDetail = Schemas['HoldingDetail']
/** A row behind one cell of the holdings table (GET /api/investments/{id}/cell/{kind}); value-history rows carry asOf/valuePaise instead. */
export interface CellRow {
  id: number | null
  txnDate?: string | null
  account?: string | null
  txnType?: string
  direction?: 'debit' | 'credit'
  amountPaise?: number
  netPaise?: number
  description?: string
  category?: string | null
  asOf?: string
  valuePaise?: number
  source?: string
}
export type NumericField<T> = { [K in keyof T]: T[K] extends number | null ? K : never }[keyof T]

// ---- Transactions
export type TxnEdit = Schemas['Edit']
export type TxnRow = Schemas['TransactionDetail']
export interface TransferCandidate {
  id: number
  txnDate: string
  account: string
  txnType: string
  counterpartyName?: string | null
  rawDescription?: string | null
  amountPaise: number
  dayGap?: number
}
export interface LinkResult {
  updated: number[]
  missing: number[]
  notCounted: number[]
}

// ---- Credit cards
export interface CardPayment {
  txnId: number
  txnDate: string
  account: string
  amountPaise: number
  paymentPaise: number
  method: string
  creditedOn?: string | null
  settlesDate?: string | null
}
export interface CardStatement {
  statementId: number
  statementDate: string
  dueDate: string | null
  totalDuePaise: number
  netChargesPaise: number
  itemisedCount: number
  unpaidPaise: number
  status: string
  payments: CardPayment[]
}
export interface CardSummary {
  id: number
  name: string
  last4: string | null
  statements: CardStatement[]
}
export interface CardTxn {
  id: number
  txnDate: string
  description: string | null
  category: string | null
  txnType: string
  direction: 'debit' | 'credit'
  amountPaise: number
}
export interface PaymentOption {
  txnId: number
  txnDate: string
  description: string | null
  txnType: string
  amountPaise: number
  remainingPaise: number
}
export type ReviewCandidate = Schemas['CardReviewCandidate']
export type ReviewStatement = Schemas['CardReviewView']
export type CardLinkInfo = Schemas['CardLinkView']

// ---- Import
export type ImportCheck = Schemas['Check']
export interface PreviewRow {
  txnDate: string
  counterpartyName?: string | null
  channel?: string | null
  rawDescription?: string | null
  description?: string | null
  txnType: string
  categoryId: number | null
  amountPaise: number
  direction: 'debit' | 'credit'
  balanceAfterPaise?: number | null
  duplicate: boolean
  narrationDiffers?: boolean
  existingNarration?: string | null
  needsReview?: boolean
  suggestedBy?: string | null
}
export interface PpfPreviewRow {
  date: string
  kind: string
  sourceChannel?: string | null
  sourceBank?: string | null
  sourceAccountLast4?: string | null
  rawDescription?: string | null
  amountPaise: number
  direction: 'debit' | 'credit'
  balanceAfterPaise?: number | null
  duplicate: boolean
}
interface PreviewCommon {
  id: number
  status: string
  periodFrom: string | null
  periodTo: string | null
  alreadyImported?: boolean
  checks: ImportCheck[]
  rowsInserted?: number
  rowsDuplicate?: number
}
export interface BankPreview extends PreviewCommon {
  kind: 'bank'
  bank: string
  account: string
  rows: PreviewRow[]
  cardMeta?: { cardMasked: string; statementDate: string; dueDate: string | null; totalDuePaise: number } | null
}
export interface PpfPreviewData extends PreviewCommon {
  kind: 'ppf'
  accountLast4: string
  rows: PpfPreviewRow[]
  investmentId?: number | null
  holding?: string
  holdingOptions?: { id: number; name: string }[]
  openDate?: string | null
  interestRateBps?: number | null
  closingPaise?: number | null
  statementDate?: string | null
  account?: string
}
export type ImportPreview = BankPreview | PpfPreviewData
export type ImportHistoryRow = Schemas['ImportHistoryRow']

// ---- Bills
export type BillPeriod = Schemas['BillPeriodView']
export type BillHint = Schemas['BillHintView']
export type BillReceiver = Schemas['BillReceiverView']
export interface BillSchedule {
  frequency: string
  dueDay?: number | null
  anchorMonth?: number | null
  dueMonthOffset?: number | null
}
export interface Bill extends BillSchedule {
  id: number
  name: string
  receiverName: string
  expectedPaise: number | null
  tolerancePct?: number
  status: string
  state: string
  lastPaid?: { date: string; amountPaise: number } | null
  nextDue?: { dueDate: string; estimated?: boolean } | null
  missed?: string[]
  periods?: BillPeriod[] | null
  paymentsCount?: number
  typicalGapDays?: number | null
}
export interface BillsData {
  today: string
  lastDataDate: string | null
  reviewCount: number
  receivers: BillReceiver[]
  bills: Bill[]
  summary: { dueThisMonthPaise: number; paidThisMonthPaise: number; overdueCount: number; overduePaise: number; upcoming30Paise: number }
}
export type BillPayment = Schemas['BillPaymentView']
export type BillCandidate = Schemas['BillCandidate']
export interface BillDetailData extends Bill {
  payFromAccount?: string | null
  payFromAccountId?: number | null
  startsOn?: string | null
  notes?: string | null
  receiver?: BillReceiver | null
  receiverId?: number
  periods: BillPeriod[]
  payments: BillPayment[]
  candidates: BillCandidate[]
}
export interface BillReviewTxn {
  id: number
  txnDate: string
  payee: string
  account: string
  amountPaise: number
  reason: string
  receivers: { name: string }[]
  options: { id: number; name: string; expectedPaise: number | null; suggestedPeriod?: string | null }[]
}
export type BillDiscovery = Schemas['BillDiscovery']
export type PayeeHit = Schemas['BillPayee']
/** What the bill form is opened with: an existing bill, or a prefill from "find recurring payments". */
export interface BillFormInit extends Partial<BillSchedule> {
  id?: number
  receiverId?: number | string
  receiverName?: string
  hintKind?: string
  hintValue?: string
  hintLabel?: string
  name?: string
  expectedPaise?: number | null
  expectedAmount?: string
  tolerancePct?: number
  payFromAccountId?: number | string | null
  startsOn?: string | null
  status?: string
  notes?: string | null
}

export interface SanityRow {
  month: string
  account: string
  openingPaise: number
  inPaise: number
  outPaise: number
  selfInPaise: number
  selfOutPaise: number
  investedPaise: number
  redeemedPaise: number
  closingPaise: number
  matchesStatement: boolean | null
  reconciles?: boolean
}
