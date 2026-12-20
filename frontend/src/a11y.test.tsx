import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import { activatable } from './a11y'

describe('activatable', () => {
  it('announces expanded state on button-like elements', () => {
    render(<div data-testid="b" {...activatable(() => {}, true, true)} />)
    expect(screen.getByTestId('b')).toHaveAttribute('role', 'button')
    expect(screen.getByTestId('b')).toHaveAttribute('aria-expanded', 'true')
  })

  it('lets a row be reached with Tab and opened with Enter or Space', async () => {
    const open = vi.fn()
    render(
      <table>
        <tbody>
          <tr data-testid="row" {...activatable(open, false)}>
            <td>Airtel</td>
          </tr>
        </tbody>
      </table>,
    )
    const row = screen.getByTestId('row')
    expect(row).not.toHaveAttribute('aria-expanded') // not allowed on a plain table row
    await userEvent.tab()
    expect(row).toHaveFocus()
    await userEvent.keyboard('{Enter}')
    await userEvent.keyboard(' ')
    expect(open).toHaveBeenCalledTimes(2)
  })

  it('still works with the mouse', async () => {
    const open = vi.fn()
    render(
      <table>
        <tbody>
          <tr data-testid="row" {...activatable(open)}>
            <td>x</td>
          </tr>
        </tbody>
      </table>,
    )
    await userEvent.click(screen.getByTestId('row'))
    expect(open).toHaveBeenCalledTimes(1)
    expect(screen.getByTestId('row')).not.toHaveAttribute('aria-expanded')
  })

  it('does not hijack keys typed inside the row', async () => {
    const open = vi.fn()
    render(
      <table>
        <tbody>
          <tr {...activatable(open)}>
            <td>
              <input aria-label="note" />
            </td>
          </tr>
        </tbody>
      </table>,
    )
    await userEvent.tab() // row first,
    await userEvent.tab() // then the input inside it
    expect(screen.getByLabelText('note')).toHaveFocus()
    await userEvent.keyboard('a b{Enter}')
    expect(open).not.toHaveBeenCalled()
  })

  it('can present as a button for non-table elements', () => {
    render(<div {...activatable(() => {}, undefined, true)}>Pick</div>)
    expect(screen.getByRole('button', { name: 'Pick' })).toBeInTheDocument()
  })
})
