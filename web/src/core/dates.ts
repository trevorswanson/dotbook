// Days are 'YYYY-MM-DD' and months 'YYYY-MM' in the person's own time zone, so they never shift.
export type Day = string
export type Month = string

const p2 = (n: number) => String(n).padStart(2, '0')
const utc = (d: Day) => Date.UTC(+d.slice(0, 4), +d.slice(5, 7) - 1, +d.slice(8, 10))
const fromUtc = (ms: number): Day => new Date(ms).toISOString().slice(0, 10)

export const dayOf = (d: Date): Day => `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}`
export const makeDay = (y: number, m: number, d: number): Day | null => {
  const day = `${y}-${p2(m)}-${p2(d)}`
  return m >= 1 && m <= 12 && d >= 1 && fromUtc(Date.UTC(y, m - 1, d)) === day ? day : null
}
export const isDay = (s: string) =>
  /^\d{4}-\d\d-\d\d$/.test(s) && makeDay(+s.slice(0, 4), +s.slice(5, 7), +s.slice(8)) === s
export const isMonth = (s: string) => /^\d{4}-(0[1-9]|1[0-2])$/.test(s)
export const addDays = (d: Day, n: number): Day => fromUtc(utc(d) + n * 86400000)
export const monthOf = (d: Day): Month => d.slice(0, 7)
export const addMonths = (m: Month, n: number): Month => {
  const i = +m.slice(0, 4) * 12 + +m.slice(5, 7) - 1 + n
  return `${Math.floor(i / 12)}-${p2((i % 12) + 1)}`
}
export const weekday = (d: Day) => new Date(utc(d)).getUTCDay() // 0 is Sunday
export const weekStart = (d: Day, first = 1): Day => addDays(d, -((weekday(d) - first + 7) % 7))
export const daysIn = (m: Month): Day[] => {
  const out: Day[] = []
  for (let d = m + '-01'; monthOf(d) === m; d = addDays(d, 1)) out.push(d)
  return out
}
/** The days of a month in weeks of seven, with null where a week begins or ends in another month. */
export const monthWeeks = (m: Month, first = 1): (Day | null)[][] => {
  const days: (Day | null)[] = daysIn(m)
  const cells = [...Array<null>((weekday(m + '-01') - first + 7) % 7).fill(null), ...days]
  while (cells.length % 7) cells.push(null)
  return Array.from({ length: cells.length / 7 }, (_, i) => cells.slice(i * 7, i * 7 + 7))
}
export const daysBetween = (a: Day, b: Day) => Math.round((utc(b) - utc(a)) / 86400000)

const fmt = (o: Intl.DateTimeFormatOptions) => {
  const f = new Intl.DateTimeFormat('en-US', { ...o, timeZone: 'UTC' })
  return (d: Day) => f.format(utc(d))
}
export const longDay = fmt({ weekday: 'long', month: 'long', day: 'numeric' })
const monthDayF = fmt({ month: 'long', day: 'numeric' })
const monthDayYearF = fmt({ month: 'long', day: 'numeric', year: 'numeric' })
/** What stands under a day's name: the date, with the year when it isn't this one. */
export const dateLine = (d: Day, today: Day) => (d.slice(0, 4) === today.slice(0, 4) ? monthDayF : monthDayYearF)(d)
export const weekdayName = fmt({ weekday: 'long' })
const shortDayF = fmt({ weekday: 'short', month: 'short', day: 'numeric' })
const shortYearF = fmt({ month: 'short', day: 'numeric', year: 'numeric' })
const monthDayShortF = fmt({ month: 'short', day: 'numeric' })
const monthF = fmt({ month: 'long', year: 'numeric' })
export const monthName = (m: Month) => (m === 'someday' ? 'Someday' : monthF(m + '-01'))

/** The title of a week's review: short enough for one line on a phone. */
export const weekTitle = (from: Day) => 'Week of ' + monthDayShortF(from)

/** A week in as few letters as will do: 21–27, or 28–3 where a month ends. */
export const weekRange = (from: Day) => `${+from.slice(8)}–${+addDays(from, 6).slice(8)}`

export function dayLabel(d: Day, today: Day): string {
  const n = daysBetween(today, d)
  if (n === 0) return 'Today'
  if (n === 1) return 'Tomorrow'
  if (n === -1) return 'Yesterday'
  return Math.abs(n) > 300 ? shortYearF(d) : shortDayF(d)
}
export function timeLabel(t: string, hours24 = false): string {
  if (hours24) return t
  const h = +t.slice(0, 2)
  const m = t.slice(3)
  return `${h % 12 || 12}${m === '00' ? '' : ':' + m} ${h < 12 ? 'AM' : 'PM'}`
}
