// What the pages show and what the buttons do, on top of the store.
import { type Captured, capture, type Kind, type Place, place } from './capture'
import { randomId, stampMs } from './clock'
import { addDays, addMonths, type Day, daysIn, type Month, monthOf, weekday, weekStart } from './dates'
import { isServers } from './seal'
import type { Edit, Rec, Store, Value } from './store'

export interface Item {
  id: string
  kind: Kind
  text: string
  body: string
  log: string
  order: number
  date: Day | null
  time: string | null
  by: boolean
  parent: string | null
  done: number | null
  dropped: boolean
  star: boolean
  idea: boolean
  created: number
}
/** A bullet as it stands on one page. sign is what it left behind when it moved on. loose is outside its own page. */
export interface Line {
  item: Item
  order: number
  sign: null | 'migrated' | 'scheduled'
  children: Line[]
  loose?: boolean
}
export interface Collection {
  id: string
  title: string
  order: number
  archived: boolean
}
export interface Habit {
  id: string
  name: string
  goal: number
  order: number
  archived: boolean
}
export interface Conflict {
  id: string
  item: string
  field: string
  value: string
  at: number
}
export interface When {
  date: Day | null
  time: string | null
  by?: boolean
}
export type Undo = () => void

/** The fields with a person's words. */
const WORDS: Record<string, string[]> = {
  item: ['text', 'body'],
  collection: ['title'],
  habit: ['name'],
  conflict: ['value'],
}
const str = (v: Value | undefined) => (typeof v === 'string' ? v : '')
const num = (v: Value | undefined) => (typeof v === 'number' ? v : 0)
const byOrder = (a: { order: number; id: string }, b: { order: number; id: string }) =>
  a.order - b.order || (a.id < b.id ? -1 : 1)
const pageKey = (log: string) => log.replace('/', ':')
export const isFuture = (log: string) => log.startsWith('f/')
const dayOfLog = (log: string): Day | null => (log.startsWith('d/') ? log.slice(2) : null)
/** The day a bullet stands on: the one it is dated, or the daily page an undated one was written on. */
export const dayOn = (i: Item): Day | null => (i.date && !i.by ? i.date : dayOfLog(i.log))
/** By date and time, and what has no date after what has one. */
const byDate = (a: Item, b: Item) =>
  ((a.date ?? 'z') + (a.time ?? '')).localeCompare((b.date ?? 'z') + (b.time ?? '')) || byOrder(a, b)

/** The same lines with every bullet once: none that the page shows elsewhere, and no mark next to the bullet itself. */
function once(lines: Line[], elsewhere: Set<string>): Line[] {
  const live = new Set(
    lines
      .flatMap((l) => [l, ...l.children])
      .filter((l) => !l.sign)
      .map((l) => l.item.id),
  )
  const seen = new Set<string>()
  const keep = ({ item: { id }, sign }: Line) =>
    !elsewhere.has(id) && !(sign && live.has(id)) && !seen.has(id) && !!seen.add(id)
  return lines.flatMap((l) => {
    const kept = keep(l)
    const children = l.children.filter(keep)
    return kept ? [{ ...l, children }] : children
  })
}
const liveOnly = (lines: Line[]) =>
  lines.flatMap((l) => {
    const children = l.children.filter((c) => !c.sign)
    return l.sign ? children : [{ ...l, children }]
  })

export class Journal {
  private cache: Item[] | null = null
  /** Called on every read, so that whatever is drawing knows to draw again when the journal changes. */
  onRead: () => void = () => {}
  constructor(
    readonly store: Store,
    private now: () => number = Date.now,
  ) {
    store.subscribe(() => {
      this.cache = null
    })
  }

  // ---- reading ----

  private rec(id: string) {
    this.onRead()
    return this.store.recs.get(id)
  }
  private get(id: string, field: string) {
    return this.rec(id)?.f[field]?.[0]
  }
  private *all(type: string): Generator<Rec> {
    this.onRead()
    for (const r of this.store.recs.values()) if (r.type === type && !r.f.deleted?.[0]) yield r
  }
  private toItem(r: Rec): Item {
    const g = (k: string) => r.f[k]?.[0]
    return {
      id: r.id,
      kind: (str(g('kind')) || 'task') as Kind,
      text: str(g('text')),
      body: str(g('body')),
      log: str(g('log')),
      order: num(g('order')),
      date: str(g('date')) || null,
      time: str(g('time')) || null,
      by: !!g('by'),
      parent: str(g('parent')) || null,
      done: num(g('done')) || null,
      dropped: !!g('dropped'),
      star: !!g('star'),
      idea: !!g('idea'),
      created: num(g('created')),
    }
  }
  item(id: string): Item | null {
    const r = this.rec(id)
    return r?.type === 'item' && !r.f.deleted?.[0] ? this.toItem(r) : null
  }
  items(): Item[] {
    this.onRead()
    this.cache ??= [...this.all('item')].map((r) => this.toItem(r))
    return this.cache
  }

  page(log: string): Line[] {
    const lines: Line[] = this.items()
      .filter((i) => i.log === log)
      .map((item) => ({ item, order: item.order, sign: null, children: [] }))
    for (const m of this.all('mark')) {
      if (m.f.log?.[0] !== log) continue
      const item = this.item(str(m.f.item?.[0]))
      if (!item || item.log === log) continue
      lines.push({
        item,
        order: num(m.f.order?.[0]),
        sign: isFuture(str(m.f.to?.[0])) ? 'scheduled' : 'migrated',
        children: [],
      })
    }
    lines.sort((a, b) => a.order - b.order || (a.item.id < b.item.id ? -1 : 1))
    const here = new Map(lines.map((l) => [l.item.id, l]))
    // Only one level deep. A bullet whose parent is on another page, or is itself nested, stands on its own.
    const nested = (l: Line) => {
      const p = l.item.parent ? here.get(l.item.parent) : undefined
      return p && p !== l && !(p.item.parent && here.has(p.item.parent)) ? p : undefined
    }
    return lines.filter((l) => {
      const p = nested(l)
      p?.children.push(l)
      return !p
    })
  }

  /** A day: what was written there, and also what is dated that day but lives on another page. Today adds what is overdue. */
  dayPage(day: Day, today: Day): { also: Item[]; lines: Line[] } {
    const log = 'd/' + day
    const also = this.items()
      .filter(
        (i) =>
          i.date &&
          !i.dropped &&
          i.log !== log &&
          (i.date === day || (day === today && i.date < today && this.isOpen(i) && !dayOfLog(i.log))),
      )
      .sort(byDate)
    return { also, lines: once(this.page(log), new Set(also.map((i) => i.id))) }
  }
  /** A month: every dated bullet on its day, and the rest in the list. Nothing is in both. */
  monthPage(month: Month): { days: Map<Day, Item[]>; list: Line[] } {
    const days = this.calendar(month)
    const list = once(
      [...this.page('m/' + month), ...liveOnly(this.page('f/' + month))],
      new Set([...days.values()].flat().map((i) => i.id)),
    )
    return { days, list }
  }
  /** The months ahead, then someday. also holds what is dated in that month but lives elsewhere, like a deadline. */
  futurePage(today: Day): { month: Month | 'someday'; lines: Line[]; also: Item[] }[] {
    const now = monthOf(today)
    const section = (i: Item) => {
      if (i.date && monthOf(i.date) > now) return monthOf(i.date)
      if (i.log.startsWith('c/')) return null
      const m = i.log === 'f/someday' ? 'someday' : i.log.slice(2, 9)
      return m > now ? m : null
    }
    const by = new Map<string, Item[]>(nextMonths(today, 12).map((m) => [m, []]))
    for (const i of this.items()) {
      const s = section(i)
      if (s && !i.dropped) by.set(s, [...(by.get(s) ?? []), i])
    }
    by.set('someday', by.get('someday') ?? [])
    const ahead = new Set([...by.values()].flat().map((i) => i.id)) // a mark is only for what has left the future log
    return [...by.keys()].sort().map((month) => {
      const here = by.get(month)!
      const own = [...this.page('f/' + month), ...liveOnly(this.page('m/' + month))]
      const all = own.flatMap((l) => [l, ...l.children])
      const live = new Set(all.filter((l) => !l.sign).map((l) => l.item.id))
      const elsewhere = all.filter((l) =>
        l.sign ? ahead.has(l.item.id) && !live.has(l.item.id) : !l.item.dropped && section(l.item) !== month,
      )
      return {
        month,
        lines: once(own, new Set(elsewhere.map((l) => l.item.id))),
        also: here.filter((i) => !live.has(i.id)).sort(byDate),
      }
    })
  }

  isOpen(i: Item) {
    return i.kind === 'task' && !i.done && !i.dropped
  }

  /** Open tasks left on earlier days, oldest first: what a daily migration goes through. */
  leftOpen(before: Day): Item[] {
    return this.items()
      .filter((i) => this.isOpen(i) && i.log.startsWith('d/') && i.log.slice(2) < before && !this.parentMovesToo(i))
      .sort((a, b) => a.log.localeCompare(b.log) || byOrder(a, b))
  }
  /** A nested task goes with its open parent, so it isn't asked about by itself. */
  private parentMovesToo(i: Item) {
    const p = i.parent ? this.item(i.parent) : null
    return !!p && p.log === i.log && this.isOpen(p)
  }
  /** Open tasks on the task pages of earlier months. */
  leftInMonths(before: Month): Item[] {
    return this.items()
      .filter((i) => this.isOpen(i) && i.log.startsWith('m/') && i.log.slice(2) < before && !this.parentMovesToo(i))
      .sort(byOrder)
  }
  /** Bullets the future log holds for this month or an earlier one. */
  waitingFor(month: Month): Item[] {
    return this.items()
      .filter(
        (i) =>
          isFuture(i.log) &&
          i.log.slice(2) <= month &&
          i.log !== 'f/someday' &&
          !i.done &&
          !i.dropped &&
          !this.parentMovesToo(i),
      )
      .sort(byDate)
  }
  /** The calendar: everything with a date, and the events of each daily page. */
  calendar(month: Month): Map<Day, Item[]> {
    const out = new Map<Day, Item[]>(daysIn(month).map((d) => [d, []]))
    for (const i of this.items()) {
      const day = i.date ?? (i.kind === 'event' && i.log.startsWith('d/') ? i.log.slice(2) : null)
      if (day && !i.dropped) out.get(day)?.push(i)
    }
    for (const list of out.values()) list.sort((a, b) => (a.time ?? '').localeCompare(b.time ?? '') || byOrder(a, b))
    return out
  }
  /** The days and months that have something on their page, for the pickers. */
  filled(): { days: Set<Day>; months: Set<Month> } {
    const [days, months] = [new Set<Day>(), new Set<Month>()]
    const see = (log: string) => {
      if (log.startsWith('d/')) days.add(log.slice(2))
      else if (log.startsWith('m/')) months.add(log.slice(2))
    }
    for (const i of this.items()) {
      see(i.log)
      if (isFuture(i.log) && i.log !== 'f/someday') months.add(i.log.slice(2))
      if (i.date && !i.dropped) days.add(i.date)
    }
    for (const m of this.all('mark')) if (this.item(str(m.f.item?.[0]))) see(str(m.f.log?.[0]))
    for (const d of days) months.add(monthOf(d))
    return { days, months }
  }
  comingUp(from: Day, to: Day): Item[] {
    return this.items()
      .filter((i) => i.date && i.date >= from && i.date <= to && !i.dropped && !i.done)
      .sort(byDate)
  }
  finished(from: Day, to: Day, dayOf: (ms: number) => Day): Item[] {
    return this.items()
      .filter((i) => i.done && i.kind === 'task' && dayOf(i.done) >= from && dayOf(i.done) <= to)
      .sort((a, b) => a.done! - b.done!)
  }
  written(kind: Kind, from: Day, to: Day): Item[] {
    const on = (i: Item) => dayOn(i) ?? ''
    return this.items()
      .filter((i) => i.kind === kind && on(i) >= from && on(i) <= to && !i.dropped)
      .sort((a, b) => on(a).localeCompare(on(b)) || byOrder(a, b))
  }
  timesMoved(id: string): number {
    let n = 0
    for (const m of this.all('mark'))
      if (m.f.item?.[0] === id && m.f.log?.[0] !== this.get(id, 'log') && /^[dm]\//.test(str(m.f.log?.[0]))) n++
    return n
  }
  /** The collection a bullet came from, to offer it back. */
  cameFrom(id: string): Collection | null {
    for (const m of this.all('mark')) {
      const log = str(m.f.log?.[0])
      if (m.f.item?.[0] === id && log.startsWith('c/') && log !== this.get(id, 'log'))
        return this.collection(log.slice(2))
    }
    return null
  }
  collections(archived = false): Collection[] {
    return [...this.all('collection')]
      .map((r) => this.toCollection(r))
      .filter((c) => c.archived === archived)
      .sort(byOrder)
  }
  collection(id: string): Collection | null {
    const r = this.rec(id)
    return r?.type === 'collection' && !r.f.deleted?.[0] ? this.toCollection(r) : null
  }
  private toCollection(r: Rec): Collection {
    return { id: r.id, title: str(r.f.title?.[0]), order: num(r.f.order?.[0]), archived: !!r.f.archived?.[0] }
  }
  habits(archived = false): Habit[] {
    return [...this.all('habit')]
      .map((r) => ({
        id: r.id,
        name: str(r.f.name?.[0]),
        goal: num(r.f.goal?.[0]) || 7,
        order: num(r.f.order?.[0]),
        archived: !!r.f.archived?.[0],
      }))
      .filter((h) => h.archived === archived)
      .sort(byOrder)
  }
  ticked(habit: string, day: Day) {
    return !!this.get(`tick:${habit}:${day}`, 'on')
  }
  ticks(habit: string, days: Day[]) {
    return days.filter((d) => this.ticked(habit, d)).length
  }
  conflicts(item?: string): Conflict[] {
    return (
      [...this.all('conflict')]
        .filter((r) => !r.f.resolved?.[0] && (!item || r.f.item?.[0] === item))
        .map((r) => ({
          id: r.id,
          item: str(r.f.item?.[0]),
          field: str(r.f.field?.[0]),
          value: str(r.f.value?.[0]),
          at: num(r.f.at?.[0]),
        }))
        // The server can't compare the words of an encrypted journal, so they may be the same.
        .filter(
          (c) =>
            this.rec(c.item) && !this.get(c.item, 'deleted') && c.value.trim() && c.value !== this.get(c.item, c.field),
        )
    )
  }
  review(id: string) {
    const g = (k: string) => this.get(id, k)
    return { answers: ['a1', 'a2', 'a3', 'a4'].map((k) => str(g(k))), done: num(g('done')) || null }
  }
  reviews(): { id: string; done: number | null }[] {
    return [...this.all('review')]
      .map((r) => ({ id: r.id, done: num(r.f.done?.[0]) || null }))
      .sort((a, b) => b.id.slice(2).localeCompare(a.id.slice(2)))
  }
  /** How far a review has come: finished, begun or not touched. */
  reviewState(id: string): 'done' | 'begun' | null {
    const { answers, done } = this.review(id)
    return done ? 'done' : answers.some((a) => a.trim()) ? 'begun' : null
  }
  /** The months that can be looked back on, newest first, each with the weeks that start in it. It goes back to the first page or review. */
  reviewMonths(today: Day): { month: Month; weeks: Day[] }[] {
    const kept = this.reviews()
      .map((r) => r.id)
      .filter((id) => this.reviewState(id))
    const weeks = kept.filter((id) => id.startsWith('w:')).map((id) => id.slice(2)) // also those from when weeks began on another day
    const now = weekStart(today, this.firstWeekday)
    const first = [monthOf(now), ...this.filled().months, ...kept.map((id) => id.slice(2, 9))].sort()[0]
    const out: { month: Month; weeks: Day[] }[] = []
    for (let month = monthOf(today); month >= first; month = addMonths(month, -1)) {
      const own = daysIn(month).filter((d) => weekday(d) === this.firstWeekday && d <= now)
      out.push({ month, weeks: [...new Set([...own, ...weeks.filter((d) => monthOf(d) === month)])].sort() })
    }
    return out
  }
  get firstWeekday() {
    const v = this.get('settings', 'weekStart')
    return typeof v === 'number' ? v : 1
  }

  /** Whether times read 15:00 instead of 3 PM. */
  get hours24() {
    return this.get('settings', 'hours24') === true
  }

  /** The one thing worth a nudge now, most basic first. */
  nudge(today: Day): { kind: 'month' | 'day' | 'review' | 'conflict'; count: number; id?: string } | null {
    const month = monthOf(today)
    const day = this.leftOpen(today).length
    if (day) return { kind: 'day', count: day }
    const waiting = this.waitingFor(month).length + this.leftInMonths(month).length
    if (waiting) return { kind: 'month', count: waiting }
    const clash = this.conflicts()[0]
    if (clash) return { kind: 'conflict', count: this.conflicts().length, id: clash.item }
    const review = this.dueReviews(today)[0]
    return review ? { kind: 'review', count: 0, id: review } : null
  }
  /** Last week and last month, if something was logged on their days and they haven't been reviewed. */
  dueReviews(today: Day): string[] {
    const week = weekStart(today, this.firstWeekday)
    const month = monthOf(today)
    return [
      ['w:' + addDays(week, -7), addDays(week, -7), week],
      ['m:' + addMonths(month, -1), addMonths(month, -1) + '-01', month + '-01'],
    ]
      .filter(
        ([id, from, next]) =>
          !this.review(id).done && this.items().some((i) => i.log >= 'd/' + from && i.log < 'd/' + next),
      )
      .map(([id]) => id)
  }
  search(query: string): Item[] {
    const words = query.toLowerCase().split(/\s+/).filter(Boolean)
    if (!words.length) return []
    return this.items()
      .filter((i) => {
        const t = (i.text + ' ' + i.body).toLowerCase()
        return words.every((w) => t.includes(w))
      })
      .sort((a, b) => b.created - a.created)
      .slice(0, 100)
  }

  // ---- writing ----

  private put(id: string, f: Record<string, Value>, type = 'item'): Undo {
    return this.store.edit([{ id, type, f }])
  }

  read(typed: string, today: Day, readDates = true): Captured {
    return capture(typed, today, readDates)
  }

  add(
    c: Captured,
    kind: Kind,
    from: string,
    today: Day,
    more: { keep?: boolean; star?: boolean; idea?: boolean; parent?: string } = {},
  ): { id: string; at: Place; undo: Undo } {
    const at = place(kind === 'task' ? c : { ...c, by: undefined }, from, today, more.keep) // only a task can be due
    const id = randomId()
    const now = this.now()
    const f: Record<string, Value> = { kind, text: c.text, log: at.log, order: now, created: now }
    if (at.date) f.date = at.date
    if (at.time) f.time = at.time
    if (at.by) f.by = true
    if (more.star) f.star = true
    if (more.idea) f.idea = true
    if (more.parent) f.parent = more.parent
    const edits: Edit[] = [{ id, type: 'item', f }]
    if (at.leaves) edits.push(this.mark(id, at.leaves, now, at.log, now))
    return { id, at, undo: this.store.edit(edits) }
  }
  private mark(item: string, log: string, order: number, to: string, at: number): Edit {
    return { id: `mark:${item}:${pageKey(log)}`, type: 'mark', f: { item, log, order, to, at } }
  }

  /** Puts a bullet, and whatever is nested under it, on another page. A trace is the mark that the old page keeps. */
  private relocate(item: Item, log: string, f: Record<string, Value>, today: Day, trace: boolean): Undo {
    if (item.log === log) return this.put(item.id, f)
    const now = this.now()
    const kids = this.items()
      .filter((i) => i.parent === item.id && i.log === item.log)
      .sort(byOrder)
    const edits: Edit[] = []
    for (const [n, i] of [item, ...kids].entries()) {
      edits.push({
        id: i.id,
        type: 'item',
        f: {
          ...(n ? (i.date || i.time ? this.datesOn(i, log, today) : {}) : { ...f, ...(i.parent && { parent: null }) }),
          log,
          order: now + n,
        },
      })
      if (trace) edits.push(this.mark(i.id, i.log, i.order, log, now))
      // Without a trace the move is a correction, so the marks that led here lead on.
      else
        for (const m of this.all('mark'))
          if (m.f.item?.[0] === i.id && m.f.to?.[0] === i.log) edits.push({ id: m.id, type: 'mark', f: { to: log } })
    }
    return this.store.edit(edits)
  }
  /** What becomes of a bullet's date on another page. A plan goes along with the page. A deadline stays what it is. */
  private datesOn(i: Item, log: string, today: Day): Record<string, Value> {
    if (i.by || log.startsWith('c/')) return {}
    const day = dayOfLog(log)
    const apart = i.date && dayOfLog(i.log) && i.log !== 'd/' + i.date // kept on the page it was written on, with a date of its own
    if (apart && day && i.date! >= day) return {}
    if (apart) return { date: null, time: null }
    if (day) return i.date || i.time || day > today ? { date: day } : {}
    return i.date ? { date: null, time: null } : {}
  }
  /** A day still to come holds only plans, so moving one from there is a change of plan and leaves no trace. */
  private traces(log: string, today: Day) {
    const day = dayOfLog(log)
    return !day || day <= today
  }

  /** Migrates a bullet to another page. */
  move(id: string, log: string, today: Day): Undo {
    const i = this.item(id)
    if (!i || i.log === log) return () => {}
    return this.relocate(i, log, this.datesOn(i, log, today), today, this.traces(i.log, today))
  }
  /** Puts a bullet on a date: this month's go to that day, later ones to the future log. */
  schedule(id: string, date: Day, today: Day): Undo {
    const i = this.item(id)
    if (!i) return () => {}
    if (i.by) return this.move(id, 'd/' + date, today) // work on it that day; it is still due when it was
    return this.relocate(
      i,
      place({ date }, 'm/' + monthOf(today), today).log,
      { date },
      today,
      this.traces(i.log, today),
    )
  }
  scheduleMonth(id: string, month: Month | 'someday', today: Day): Undo {
    const i = this.item(id)
    if (!i) return () => {}
    return this.relocate(
      i,
      (month === monthOf(today) ? 'm/' : 'f/') + month,
      i.by ? {} : { date: null, time: null },
      today,
      this.traces(i.log, today),
    )
  }

  /** The page a bullet is on once it has this date: the same one that a new bullet with that date goes to. */
  pageWhen(i: Item, when: When, today: Day): string {
    const { date, by } = this.settled(i, when)
    if ((date === i.date && by === i.by) || i.log.startsWith('c/')) return i.log
    if (date) return by ? i.log : place({ date }, i.log, today, false).log
    const day = dayOfLog(i.log)
    return day && day > today ? 'm/' + monthOf(day) : i.log
  }
  private settled(i: Item, when: When) {
    const date = when.date ?? (when.time ? dayOfLog(i.log) : null) // a time on a daily page is a time that day
    return { date, time: when.time, by: !!when.by && !!date && i.kind === 'task' }
  }
  /** Gives a bullet a date or a time, changes them or takes them away. */
  setWhen(id: string, when: When, today: Day): Undo {
    const i = this.item(id)
    if (!i) return () => {}
    const log = this.pageWhen(i, when, today)
    const [was, day] = [dayOfLog(i.log), dayOfLog(log)]
    const trace = was
      ? was <= today && !(day && day <= today)
      : i.log.startsWith('m/') && !log.slice(2).startsWith(i.log.slice(2))
    return this.relocate(i, log, this.settled(i, when), today, trace)
  }
  /** Only a task can have a deadline. As an event or a note it goes to the day itself. */
  setKind(id: string, kind: Kind, today: Day): Undo {
    const i = this.item(id)
    if (!i) return () => {}
    if (!i.by || kind === 'task') return this.put(id, { kind })
    const log = this.pageWhen(i, { ...i, by: false }, today)
    return this.relocate(i, log, { kind, by: false }, today, this.traces(i.log, today))
  }
  setDone(id: string, done: boolean): Undo {
    return this.put(id, done ? { done: this.now(), dropped: false } : { done: null })
  }
  setDropped(id: string, dropped: boolean): Undo {
    return this.put(id, dropped ? { dropped: true, done: null } : { dropped: false })
  }
  change(id: string, f: Partial<Record<'text' | 'body' | 'star' | 'idea', Value>>): Undo {
    return this.put(id, f)
  }
  remove(id: string): Undo {
    const kids = this.items().filter((i) => i.parent === id)
    return this.store.edit([
      ...kids.map((k) => ({ id: k.id, type: 'item', f: { parent: null } })),
      { id, type: 'item', f: { deleted: true } },
    ])
  }
  /** Moves a bullet one place up or down among its neighbors on the page. */
  shift(id: string, by: -1 | 1): Undo {
    const item = this.item(id)
    if (!item) return () => {}
    const page = this.page(item.log)
    const row = page.some((l) => l.item.id === id)
      ? page
      : (page.find((l) => l.children.some((c) => c.item.id === id))?.children ?? [])
    const at = row.findIndex((l) => l.item.id === id)
    const over = row[at + by]
    if (!over) return () => {}
    const beyond = row[at + 2 * by]
    return this.put(id, { order: beyond ? (over.order + beyond.order) / 2 : over.order + by * 1000 })
  }
  /** Nests a bullet under the one above it, or takes it out again. */
  nest(id: string, under: boolean): Undo {
    const item = this.item(id)
    if (!item) return () => {}
    if (!under) return this.put(id, { parent: null })
    const page = this.page(item.log)
    const above = page[page.findIndex((l) => l.item.id === id) - 1]
    if (!above) return () => {}
    const kids = this.items().filter((i) => i.parent === id)
    return this.store.edit(
      [id, ...kids.map((k) => k.id)].map((k) => ({ id: k, type: 'item', f: { parent: above.item.id } })),
    )
  }

  addCollection(title: string): string {
    const id = randomId()
    this.put(id, { title, order: this.now() }, 'collection')
    return id
  }
  changeCollection(id: string, f: { title?: string; archived?: boolean; deleted?: boolean }): Undo {
    return this.put(id, f, 'collection')
  }
  addHabit(name: string, goal: number): string {
    const id = randomId()
    this.put(id, { name, goal, order: this.now(), created: this.now() }, 'habit')
    return id
  }
  changeHabit(id: string, f: { name?: string; goal?: number; archived?: boolean; deleted?: boolean }): Undo {
    return this.put(id, f, 'habit')
  }
  tick(habit: string, date: Day, on: boolean): Undo {
    return this.put(`tick:${habit}:${date}`, { habit, date, on }, 'tick')
  }
  answer(review: string, n: number, text: string): Undo {
    return this.put(review, { ['a' + (n + 1)]: text }, 'review')
  }
  finishReview(id: string, done = true): Undo {
    return this.put(id, { done: done ? this.now() : null }, 'review')
  }
  setHours24(on: boolean): Undo {
    return this.put('settings', { hours24: on }, 'settings')
  }
  setFirstWeekday(day: number): Undo {
    return this.put('settings', { weekStart: day }, 'settings')
  }
  /**
   * Empties the words of what was deleted before a time, and of conflicts that were settled before it. The server does
   * this for a journal that it can read. Returns how many entries it changed.
   */
  erase(before: number): number {
    const long = (r: Rec, field: string) => r.f[field]?.[0] === true && stampMs(r.f[field][1]) < before
    const gone = new Set([...this.store.recs.values()].filter((r) => long(r, 'deleted')).map((r) => r.id))
    const edits: Edit[] = []
    for (const r of this.store.recs.values()) {
      const lost = r.type === 'conflict' && gone.has(str(r.f.item?.[0]))
      if (!gone.has(r.id) && !lost && !(r.type === 'conflict' && long(r, 'resolved'))) continue
      const f: Edit['f'] = {}
      if (lost && !r.f.resolved?.[0]) f.resolved = true
      // Words from a device that was offline may be newer than the deletion. The server empties its own conflicts,
      // some time after they were settled.
      if (!isServers(r.id))
        for (const k of WORDS[r.type] ?? []) if (r.f[k]?.[0] && stampMs(r.f[k][1]) < before) f[k] = ''
      if (Object.keys(f).length) edits.push({ id: r.id, type: r.type, f })
    }
    if (edits.length) this.store.edit(edits)
    return edits.length
  }
  /** Everything on this device, in the form that the server gives it in when it can read the journal. */
  export() {
    const records = [...this.store.recs.values()].map((r) => ({
      id: r.id,
      type: r.type,
      f: Object.fromEntries(Object.entries(r.f).map(([k, [v, ts]]) => [k, { v, ts }])),
    }))
    return { format: 1, records }
  }
  settle(c: Conflict, useOther: boolean): Undo {
    const edits: Edit[] = [{ id: c.id, type: 'conflict', f: { resolved: true } }]
    const type = this.rec(c.item)?.type
    if (useOther && type) edits.unshift({ id: c.item, type, f: { [c.field]: c.value } })
    return this.store.edit(edits)
  }
}

export const nextMonths = (today: Day, n: number) =>
  Array.from({ length: n }, (_, i) => addMonths(monthOf(today), i + 1))
