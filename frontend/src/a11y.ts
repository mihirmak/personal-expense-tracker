import type { KeyboardEvent } from 'react'

/**
 * Props that make a clickable row / cell usable from the keyboard: it can be focused (Tab) and activated with Enter or Space.
 * Only a key pressed on the element itself counts, so typing inside an input or pressing a button within the row is left alone.
 * Spread it next to the existing onClick:  <tr {...activatable(() => toggle(id), open)}> .
 * `expanded` is announced to screen readers, but only where ARIA allows it: on `asButton` elements. A plain table row may not carry
 * aria-expanded (axe: aria-conditional-attr), so rows are still focusable and activatable but do not announce the state.
 */
export function activatable(onActivate: () => void, expanded?: boolean, asButton = false) {
  return {
    tabIndex: 0,
    onClick: onActivate,
    onKeyDown: (e: KeyboardEvent<HTMLElement>) => {
      if (e.target !== e.currentTarget) return
      if (e.key === 'Enter' || e.key === ' ') {
        e.preventDefault()
        onActivate()
      }
    },
    ...(expanded === undefined || !asButton ? {} : { 'aria-expanded': expanded }),
    ...(asButton ? { role: 'button' as const } : {}),
  }
}
