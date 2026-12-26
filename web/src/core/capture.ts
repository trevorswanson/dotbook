// Reads dates and times out of what was typed. The same rules exist in Kotlin; spec/capture.json holds both to them.
import { addDays, addMonths, type Day, isDay, isMonth, type Month, makeDay, monthOf, weekday, weekStart } from './dates'

export type Kind = 'task' | 'event' | 'note'
export interface Captured {
  text: string
  kind?: Kind
  date?: Day
  month?: Month | 'someday'
  time?: string
  by?: boolean
}

const MONTHS =
  'jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?'
const DAYS = 'sunday|monday|tuesday|wednesday|thursday|friday|saturday'
const SHORT = 'sun|mon|tues?|wed|thu(?:rs?)?|fri|sat'
const PRE = '(?:(on|by|before|due(?:\\s+(?:on|by))?)\\s+(?:the\\s+)?)?'
const monthNo = (s: string) => 'janfebmaraprmayjunjulaugsepoctnovdec'.indexOf(s.slice(0, 3).toLowerCase()) / 3 + 1
const dayNo = (s: string) => 'sunmontuewedthufrisat'.indexOf(s.slice(0, 3).toLowerCase()) / 3
const isBy = (pre?: string) => !!pre && !/^on$/i.test(pre)

type Found = Pick<Captured, 'date' | 'month' | 'by'>
type Rule = [RegExp, (m: RegExpMatchArray, today: Day, atEnd: boolean) => Found | null]
const re = (s: string) => new RegExp(`(?:^|\\s)${s}(?=$|[\\s,.;!?)])`, 'gi')

const coming = (today: Day, month: number, day: number, year?: string): Day | null => {
  if (year) return makeDay(year.length === 2 ? 2000 + +year : +year, month, day)
  const y = +today.slice(0, 4)
  const d = makeDay(y, month, day)
  return d && d >= today ? d : makeDay(y + 1, month, day)
}
const ok = (date: Day | null, pre?: string): Found | null => (date ? { date, ...(isBy(pre) && { by: true }) } : null)

const rules: Rule[] = [
  [
    re(`${PRE}(today|tonight|tomorrow|yesterday)`),
    (m, t) => ok(addDays(t, { tomorrow: 1, yesterday: -1 }[m[2].toLowerCase()] ?? 0), m[1]),
  ],
  [re(`${PRE}(?:(this|next)\\s+)?(${DAYS})`), (m, t) => ok(dayFor(t, dayNo(m[3]), m[2]), m[1])],
  [
    re(`(?:(on|by|before|due(?:\\s+(?:on|by))?)\\s+(?:(this|next)\\s+)?|(this|next)\\s+)(${SHORT})`),
    (m, t) => ok(dayFor(t, dayNo(m[4]), m[2] ?? m[3]), m[1]),
  ],
  [
    re(`${PRE}(${MONTHS})\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{4}))?`),
    (m, t) => ok(coming(t, monthNo(m[2]), +m[3], m[4]), m[1]),
  ],
  [
    re(`${PRE}(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?(${MONTHS})(?:,?\\s+(\\d{4}))?`),
    (m, t) => ok(coming(t, monthNo(m[3]), +m[2], m[4]), m[1]),
  ],
  [re(`${PRE}(\\d{4})-(\\d\\d)-(\\d\\d)`), (m) => ok(makeDay(+m[2], +m[3], +m[4]), m[1])],
  // 1/2 can be half a gallon, so a bare one only counts at the end.
  [
    re(`${PRE}(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d\\d))?`),
    (m, t, end) => (m[1] || m[4] || end ? ok(coming(t, +m[2], +m[3], m[4]), m[1]) : null),
  ],
  [
    re(`(on|by|before|due(?:\\s+(?:on|by))?)\\s+the\\s+(\\d{1,2})(?:st|nd|rd|th)`),
    (m, t) => {
      const here = makeDay(+t.slice(0, 4), +t.slice(5, 7), +m[2])
      const next = addMonths(monthOf(t), 1)
      return ok(here && here >= t ? here : makeDay(+next.slice(0, 4), +next.slice(5), +m[2]), m[1])
    },
  ],
  [
    re(`in\\s+(\\d{1,3}|an?)\\s+(day|week|month)s?`),
    (m, t) => {
      const n = /^a/i.test(m[1]) ? 1 : +m[1]
      if (/^m/i.test(m[2])) return { month: addMonths(monthOf(t), n) }
      return { date: addDays(t, /^w/i.test(m[2]) ? n * 7 : n) }
    },
  ],
  [re('next\\s+week'), (_, t) => ({ date: addDays(weekStart(t), 7) })],
  [re('next\\s+month'), (_, t) => ({ month: addMonths(monthOf(t), 1) })],
  [
    re(`(?:in|by)\\s+(${MONTHS})(?:\\s+(\\d{4}))?`),
    (m, t) => {
      const y = +(m[2] ?? t.slice(0, 4))
      const month = `${y}-${String(monthNo(m[1])).padStart(2, '0')}`
      return { month: !m[2] && month < monthOf(t) ? addMonths(month, 12) : month }
    },
  ],
  [re('someday'), (_m, _t, end) => (end ? { month: 'someday' } : null)],
]

function dayFor(today: Day, day: number, which?: string): Day {
  if (/^next$/i.test(which ?? '')) return addDays(weekStart(today), 7 + ((day + 6) % 7))
  return addDays(today, (day - weekday(today) + 7) % 7 || 7)
}

const p2 = (n: number) => String(n).padStart(2, '0')
const timeRules: [RegExp, (m: RegExpMatchArray) => { time: string; by?: boolean } | null][] = [
  [
    re('(?:(by|before)\\s+|at\\s+|@\\s*)?(\\d{1,2})(?::([0-5]\\d))?\\s*(am|pm)'),
    (m) => {
      const h = +m[2]
      if (h < 1 || h > 12) return null
      return { time: `${p2((h % 12) + (/pm/i.test(m[4]) ? 12 : 0))}:${m[3] ?? '00'}`, ...(m[1] && { by: true }) }
    },
  ],
  [
    re('(?:(by|before)\\s+|at\\s+|@\\s*)?([01]?\\d|2[0-3]):([0-5]\\d)'),
    (m) => ({ time: `${p2(+m[2])}:${m[3]}`, ...(m[1] && { by: true }) }),
  ],
  [
    re('(?:at|by)\\s+(noon|midnight)'),
    (m) => ({ time: /noon/i.test(m[1]) ? '12:00' : '00:00', ...(/^\s*by/i.test(m[0]) && { by: true }) }),
  ],
]

/** The last match wins: people put the date at the end. */
function last<T>(text: string, list: [RegExp, (m: RegExpMatchArray, atEnd: boolean) => T | null][]) {
  let best: { value: T; from: number; to: number } | null = null
  for (const [r, read] of list) {
    for (const m of text.matchAll(r)) {
      const from = m.index!
      const to = from + m[0].length
      const value = read(m, !text.slice(to).trim())
      if (value && (!best || to > best.to || (to === best.to && from < best.from))) best = { value, from, to }
    }
  }
  return best
}
const cut = (s: string, from: number, to: number) => (s.slice(0, from) + ' ' + s.slice(to)).replace(/\s+/g, ' ').trim()

export function capture(typed: string, today: Day, readDates = true): Captured {
  let text = typed.replace(/\s+/g, ' ').trim()
  const out: Captured = { text }
  const sign = /^([-–—]|o|[.•*])\s+(?=\S)/.exec(text)
  if (sign) {
    out.kind = sign[1] === 'o' ? 'event' : /[.•*]/.test(sign[1]) ? 'task' : 'note'
    text = text.slice(sign[0].length)
  }
  if (readDates) {
    const day = last<Found>(
      text,
      rules.map(([r, f]) => [r, (m, end) => f(m, today, end)]),
    )
    if (day && cut(text, day.from, day.to)) {
      Object.assign(out, day.value)
      text = cut(text, day.from, day.to)
    }
    const time = out.month ? null : last(text, timeRules)
    if (time && cut(text, time.from, time.to)) {
      Object.assign(out, time.value)
      text = cut(text, time.from, time.to)
      if (!out.kind && !out.by) out.kind = 'event'
    }
    if (out.date || out.month || out.time) text = text[0].toUpperCase() + text.slice(1)
  }
  out.text = text
  return out
}

export interface Place {
  log: string
  date?: Day
  time?: string
  by?: boolean
  leaves?: string
}

/**
 * Which page a bullet with this date belongs on, and so where a new one goes. A date puts it on that day, or in the future
 * log when the month is still to come. A deadline doesn't move it, and a collection keeps what is written in it.
 * keep decides that for a day or a collection.
 */
export function place(c: Omit<Captured, 'text' | 'kind'>, from: string, today: Day, keep?: boolean): Place {
  const onDay = from.startsWith('d/') ? from.slice(2) : null
  // Written on a day to come, or with a time, it is meant for the day of that page.
  const day = c.date ?? (onDay && (c.time || onDay > today) ? onDay : undefined)
  const leaving = (log: string) =>
    log !== from && (onDay ? onDay <= today : from.startsWith('c/')) ? { leaves: from } : {}
  if (c.month) {
    if (keep) return { log: from }
    const log = c.month === monthOf(today) ? 'm/' + c.month : 'f/' + c.month
    return { log, ...leaving(log) }
  }
  if (!day) return { log: from, ...(c.time && { time: c.time }) }
  const dated = { date: day, ...(c.time && { time: c.time }), ...(c.by && { by: true }) }
  const stays = c.by || from.startsWith('c/')
  if (onDay || from.startsWith('c/') ? (keep ?? stays) : stays) return { log: from, ...dated }
  if (day <= today) return { log: 'd/' + day, ...dated }
  const log = monthOf(day) === monthOf(today) ? 'd/' + day : 'f/' + monthOf(day)
  return { log, ...dated, ...leaving(log) }
}

/**
 * The page to write on while reviewing: the time that the review looks ahead to. For a month that is the next month's list.
 * A week has no page of its own, so it is the first day of the next week. Neither is ever over: a review done late writes on
 * this month, or on tomorrow.
 */
export function reviewTarget(id: string, today: Day): string {
  const [kind, period] = id.split(':')
  const later = (a: string, b: string) => (a > b ? a : b)
  if (kind === 'm' && isMonth(period)) return 'm/' + later(addMonths(period, 1), monthOf(today))
  if (kind === 'w' && isDay(period)) return 'd/' + later(addDays(period, 7), addDays(today, 1))
  return 'd/' + today
}
