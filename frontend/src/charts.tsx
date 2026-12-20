import { inr } from './api'

export interface TrendPoint {
  label: string
  income: number
  spend: number
}

const W = 720
const H = 220
const PAD = { l: 64, r: 16, t: 14, b: 28 }

/** Compact rupee label for an axis tick: 1.2L, 3.4Cr. */
export function short(paise: number): string {
  const r = Math.abs(paise) / 100
  const s = r >= 1e7 ? (r / 1e7).toFixed(1) + 'Cr' : r >= 1e5 ? (r / 1e5).toFixed(1) + 'L' : r >= 1e3 ? (r / 1e3).toFixed(0) + 'k' : r.toFixed(0)
  return (paise < 0 ? '-' : '') + s
}

/**
 * Income against spend per month. Two lines told apart by dash as well as colour; the full numbers are in the table below the chart,
 * so the figure is a summary, not the only way to read the data (it is hidden from screen readers and replaced by a text summary).
 */
export function TrendChart({ points }: { points: TrendPoint[] }) {
  if (points.length < 2) return null
  const max = Math.max(1, ...points.flatMap((p) => [p.income, p.spend]))
  const x = (i: number) => PAD.l + (i * (W - PAD.l - PAD.r)) / (points.length - 1)
  const y = (v: number) => PAD.t + (1 - v / max) * (H - PAD.t - PAD.b)
  const path = (k: 'income' | 'spend') => points.map((p, i) => `${i ? 'L' : 'M'}${x(i).toFixed(1)},${y(p[k]).toFixed(1)}`).join(' ')
  const ticks = [0, 0.5, 1].map((f) => f * max)
  const every = Math.ceil(points.length / 8)
  const best = points.reduce((a, b) => (b.income - b.spend > a.income - a.spend ? b : a))
  const worst = points.reduce((a, b) => (b.income - b.spend < a.income - a.spend ? b : a))
  return (
    <figure className="trend">
      <figcaption className="muted">
        Income vs spend, {points[0].label} to {points[points.length - 1].label}
      </figcaption>
      <p className="sr-only">
        Best month {best.label}: income {inr(best.income)}, spend {inr(best.spend)}. Weakest month {worst.label}: income {inr(worst.income)}, spend{' '}
        {inr(worst.spend)}.
      </p>
      <svg viewBox={`0 0 ${W} ${H}`} role="img" aria-hidden="true" focusable="false" style={{ width: '100%', maxWidth: W, height: 'auto' }}>
        {ticks.map((t) => (
          <g key={t}>
            <line x1={PAD.l} x2={W - PAD.r} y1={y(t)} y2={y(t)} stroke="currentColor" opacity={0.12} />
            <text x={PAD.l - 6} y={y(t) + 4} textAnchor="end" fontSize={11} fill="currentColor" opacity={0.7}>
              {short(t)}
            </text>
          </g>
        ))}
        {points.map((p, i) =>
          i % every === 0 ? (
            <text key={p.label} x={x(i)} y={H - 8} textAnchor="middle" fontSize={11} fill="currentColor" opacity={0.7}>
              {p.label}
            </text>
          ) : null,
        )}
        <path d={path('income')} fill="none" stroke="#1f77b4" strokeWidth={2} />
        <path d={path('spend')} fill="none" stroke="#d95f02" strokeWidth={2} strokeDasharray="6 4" />
        <text x={x(points.length - 1)} y={y(points[points.length - 1].income) - 6} textAnchor="end" fontSize={11} fill="#1f77b4">
          Income
        </text>
        <text x={x(points.length - 1)} y={y(points[points.length - 1].spend) + 14} textAnchor="end" fontSize={11} fill="#d95f02">
          Spend
        </text>
      </svg>
    </figure>
  )
}
