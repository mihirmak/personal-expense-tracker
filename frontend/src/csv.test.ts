import { expect, it } from 'vitest'
import { csvCell, rupees, toCsv } from './csv'

it('quotes commas, quotes and newlines', () => {
  expect(csvCell('a,b')).toBe('"a,b"')
  expect(csvCell('say "hi"')).toBe('"say ""hi"""')
  expect(csvCell('x\ny')).toBe('"x\ny"')
  expect(csvCell(null)).toBe('')
  expect(csvCell(12)).toBe('12')
})
it('defuses spreadsheet formulas in text but keeps negative numbers', () => {
  expect(csvCell('=HYPERLINK("x")')).toBe('"\'=HYPERLINK(""x"")"')
  expect(csvCell('+91 99999')).toBe("'+91 99999")
  expect(csvCell(-5)).toBe('-5')
})
it('builds rows with CRLF and formats paise', () => {
  expect(toCsv(['a', 'b'], [[1, 'x']])).toBe('a,b\r\n1,x\r\n')
  expect(rupees(123450)).toBe('1234.50')
  expect(rupees(-5)).toBe('-0.05')
})
