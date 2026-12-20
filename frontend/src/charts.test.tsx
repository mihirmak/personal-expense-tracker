import { render, screen } from '@testing-library/react'
import { expect, it } from 'vitest'
import { TrendChart, short } from './charts'

it('abbreviates rupee amounts', () => {
  expect(short(0)).toBe('0')
  expect(short(250000)).toBe('3k')
  expect(short(12000000)).toBe('1.2L')
  expect(short(-50000000)).toBe('-5.0L')
})
it('renders nothing for fewer than two months', () => {
  const { container } = render(<TrendChart points={[{ label: 'Jan', income: 1, spend: 1 }]} />)
  expect(container).toBeEmptyDOMElement()
})
it('gives screen readers the best and weakest month as text', () => {
  render(
    <TrendChart
      points={[
        { label: 'Jan 2026', income: 1000000, spend: 200000 },
        { label: 'Feb 2026', income: 500000, spend: 900000 },
      ]}
    />,
  )
  expect(screen.getByText(/Best month Jan 2026/)).toBeInTheDocument()
  expect(screen.getByText(/Weakest month Feb 2026/)).toBeInTheDocument()
})
