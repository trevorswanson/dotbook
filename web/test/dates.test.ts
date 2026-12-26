import { expect, test } from 'vitest'
import { syncedLabel } from '../src/core/dates'

const minute = 60000
const now = new Date(2027, 2, 10, 15, 5).getTime()
const label = (ago: number, hours24 = false, locale = 'en-US') =>
  syncedLabel(now - ago, now, hours24, locale).replaceAll('\u202f', ' ')

test('the last sync: minutes at first, then the time, then the date as the person writes it', () => {
  expect(label(0)).toBe('Last synced just now')
  expect(label(-9000)).toBe('Last synced just now')
  expect(label(minute)).toBe('Last synced 1 minute ago')
  expect(label(5 * minute - 1)).toBe('Last synced 4 minutes ago')
  expect(label(5 * minute)).toBe('Last synced at 3:00 PM')
  expect(label(24 * 60 * minute - 1, true)).toBe('Last synced at 15:05')
  expect(label(15 * 60 * minute, true)).toBe('Last synced at 00:05')
  expect(label(24 * 60 * minute)).toBe('Last synced on 3/9/2027, 3:05 PM')
  expect(label(24 * 60 * minute, true, 'en-GB')).toBe('Last synced on 09/03/2027, 15:05')
  expect(label(24 * 60 * minute, true, 'de')).toBe('Last synced on 9.3.2027, 15:05')
})
