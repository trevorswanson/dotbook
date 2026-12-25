// What the pages show and what the buttons do, on top of the store.
import { capture, place, type Captured, type Kind, type Place } from './capture'
import { randomId } from './clock'
import { addDays, addMonths, daysIn, monthOf, weekStart, type Day, type Month } from './dates'
import type { Edit, Rec, Store, Value } from './store'

export interface Item {
  id: string; kind: Kind; text: string; body: string; log: string; order: number
  date: Day | null; time: string | null; by: boolean; parent: string | null
  done: number | null; dropped: boolean; star: boolean; idea: boolean; created: number
}
/** A bullet as it stands on one page. sign is what it left behind when it moved on. loose is outside its own page. */
export interface Line { item: Item; order: number; sign: null | 'migrated' | 'scheduled'; children: Line[]; loose?: boolean }
export interface Collection { id: string; title: string; order: number; archived: boolean }
export interface Habit { id: string; name: string; goal: number; order: number; archived: boolean }
export interface Conflict { id: string; item: string; field: string; value: string; at: number }
export type Undo = () => void

const str = (v: Value | undefined) => (typeof v === 'string' ? v : '')
const num = (v: Value | undefined) => (typeof v === 'number' ? v : 0)
const byOrder = (a: { order: number; id: string }, b: { order: number; id: string }) => a.order - b.order || (a.id < b.id ? -1 : 1)
const pageKey = (log: string) => log.replace('/', ':')
export const isFuture = (log: string) => log.startsWith('f/')

export class Journal {
  private cache: Item[] | null = null
  /** Called on every read, so that whatever is drawing knows to draw again when the journal changes. */
  onRead: () => void = () => {}
  constructor(readonly store: Store, private now: () => number = Date.now) {
    store.subscribe(() => { this.cache = null })
  }

  // ---- reading ----

  private rec(id: string) { this.onRead(); return this.store.recs.get(id) }
  private get(id: string, field: string) { return this.rec(id)?.f[field]?.[0] }
  private *all(type: string): Generator<Rec> {
    this.onRead()
    for (const r of this.store.recs.values()) if (r.type === type && !r.f.deleted?.[0]) yield r
  }
  private toItem(r: Rec): Item {
    const g = (k: string) => r.f[k]?.[0]
    return {
      id: r.id, kind: (str(g('kind')) || 'task') as Kind, text: str(g('text')), body: str(g('body')), log: str(g('log')),
      order: num(g('order')), date: str(g('date')) || null, time: str(g('time')) || null, by: !!g('by'), parent: str(g('parent')) || null,
      done: num(g('done')) || null, dropped: !!g('dropped'), star: !!g('star'), idea: !!g('idea'), created: num(g('created')),
    }
  }
  item(id: string): Item | null {
    const r = this.rec(id)
    return r?.type === 'item' && !r.f.deleted?.[0] ? this.toItem(r) : null
  }
  items(): Item[] { this.onRead(); return (this.cache ??= [...this.all('item')].map((r) => this.toItem(r))) }

  page(log: string): Line[] {
    const lines: Line[] = this.items().filter((i) => i.log === log).map((item) => ({ item, order: item.order, sign: null, children: [] }))
    for (const m of this.all('mark')) {
      if (m.f.log?.[0] !== log) continue
      const item = this.item(str(m.f.item?.[0]))
      if (!item || item.log === log) continue
      lines.push({ item, order: num(m.f.order?.[0]), sign: isFuture(str(m.f.to?.[0])) ? 'scheduled' : 'migrated', children: [] })
    }
    lines.sort((a, b) => a.order - b.order || (a.item.id < b.item.id ? -1 : 1))
    const here = new Map(lines.map((l) => [l.item.id, l]))
    // Only one level deep. A bullet whose parent is on another page, or is itself nested, stands on its own.
    const nested = (l: Line) => {
      const p = l.item.parent ? here.get(l.item.parent) : undefined
      return p && p !== l && !(p.item.parent && here.has(p.item.parent)) ? p : undefined
    }
    return lines.filter((l) => { const p = nested(l); p?.children.push(l); return !p })
  }

  /** Dated today, or due by now, but living on another page. */
  alsoToday(today: Day): Item[] {
    return this.items().filter((i) => {
      if (!i.date || i.log === 'd/' + today || i.dropped) return false
      if (i.date === today) return true
      return i.date < today && i.kind === 'task' && !i.done && (i.log.startsWith('c/') || isFuture(i.log))
    }).sort((a, b) => (a.date! + (a.time ?? '')).localeCompare(b.date! + (b.time ?? '')))
  }

  isOpen(i: Item) { return i.kind === 'task' && !i.done && !i.dropped }

  /** Open tasks left on earlier days, oldest first: what a daily migration goes through. */
  leftOpen(before: Day, from: Day = ''): Item[] {
    return this.items().filter((i) => this.isOpen(i) && i.log.startsWith('d/') && i.log.slice(2) < before && i.log.slice(2) >= from && !this.parentMovesToo(i))
      .sort((a, b) => a.log.localeCompare(b.log) || byOrder(a, b))
  }
  /** A nested task goes with its open parent, so it isn't asked about by itself. */
  private parentMovesToo(i: Item) {
    const p = i.parent ? this.item(i.parent) : null
    return !!p && p.log === i.log && this.isOpen(p)
  }
  /** Open tasks on the task pages of earlier months. */
  leftInMonths(before: Month): Item[] {
    return this.items().filter((i) => this.isOpen(i) && i.log.startsWith('m/') && i.log.slice(2) < before && !this.parentMovesToo(i)).sort(byOrder)
  }
  /** Bullets the future log holds for this month or an earlier one. */
  waitingFor(month: Month): Item[] {
    return this.items().filter((i) => isFuture(i.log) && i.log.slice(2) <= month && i.log !== 'f/someday' && !i.done && !i.dropped && !this.parentMovesToo(i))
      .sort((a, b) => (a.date ?? 'z').localeCompare(b.date ?? 'z') || byOrder(a, b))
  }
  /** The calendar page: events by day, and tasks that have a date. */
  calendar(month: Month): Map<Day, Item[]> {
    const out = new Map<Day, Item[]>(daysIn(month).map((d) => [d, []]))
    for (const i of this.items()) {
      const day = i.date ?? (i.kind === 'event' && i.log.startsWith('d/') ? i.log.slice(2) : null)
      if (day && !i.dropped && i.kind !== 'note') out.get(day)?.push(i)
    }
    for (const list of out.values()) list.sort((a, b) => (a.time ?? '').localeCompare(b.time ?? '') || byOrder(a, b))
    return out
  }
  comingUp(from: Day, to: Day): Item[] {
    return this.items().filter((i) => i.date && i.date >= from && i.date <= to && !i.dropped && !i.done)
      .sort((a, b) => (a.date! + (a.time ?? '')).localeCompare(b.date! + (b.time ?? '')))
  }
  finished(from: Day, to: Day, dayOf: (ms: number) => Day): Item[] {
    return this.items().filter((i) => i.done && i.kind === 'task' && dayOf(i.done) >= from && dayOf(i.done) <= to).sort((a, b) => a.done! - b.done!)
  }
  written(kind: Kind, from: Day, to: Day): Item[] {
    return this.items().filter((i) => i.kind === kind && i.log >= 'd/' + from && i.log <= 'd/' + to && !i.dropped)
      .sort((a, b) => a.log.localeCompare(b.log) || byOrder(a, b))
  }
  timesMoved(id: string): number {
    let n = 0
    for (const m of this.all('mark')) if (m.f.item?.[0] === id && m.f.log?.[0] !== this.get(id, 'log') && /^[dm]\//.test(str(m.f.log?.[0]))) n++
    return n
  }
  /** The collection a bullet came from, to offer it back. */
  cameFrom(id: string): Collection | null {
    for (const m of this.all('mark')) {
      const log = str(m.f.log?.[0])
      if (m.f.item?.[0] === id && log.startsWith('c/') && log !== this.get(id, 'log')) return this.collection(log.slice(2))
    }
    return null
  }
  collections(archived = false): Collection[] {
    return [...this.all('collection')].map((r) => this.toCollection(r)).filter((c) => c.archived === archived).sort(byOrder)
  }
  collection(id: string): Collection | null {
    const r = this.rec(id)
    return r?.type === 'collection' && !r.f.deleted?.[0] ? this.toCollection(r) : null
  }
  private toCollection(r: Rec): Collection {
    return { id: r.id, title: str(r.f.title?.[0]), order: num(r.f.order?.[0]), archived: !!r.f.archived?.[0] }
  }
  habits(archived = false): Habit[] {
    return [...this.all('habit')].map((r) => ({
      id: r.id, name: str(r.f.name?.[0]), goal: num(r.f.goal?.[0]) || 7, order: num(r.f.order?.[0]), archived: !!r.f.archived?.[0],
    })).filter((h) => h.archived === archived).sort(byOrder)
  }
  ticked(habit: string, day: Day) { return !!this.get(`tick:${habit}:${day}`, 'on') }
  ticks(habit: string, days: Day[]) { return days.filter((d) => this.ticked(habit, d)).length }
  conflicts(item?: string): Conflict[] {
    return [...this.all('conflict')].filter((r) => !r.f.resolved?.[0] && (!item || r.f.item?.[0] === item)).map((r) => ({
      id: r.id, item: str(r.f.item?.[0]), field: str(r.f.field?.[0]), value: str(r.f.value?.[0]), at: num(r.f.at?.[0]),
    })).filter((c) => this.rec(c.item) && !this.get(c.item, 'deleted'))
  }
  review(id: string) {
    const g = (k: string) => this.get(id, k)
    return { answers: ['a1', 'a2', 'a3', 'a4'].map((k) => str(g(k))), done: num(g('done')) || null }
  }
  reviews(): { id: string; done: number | null }[] {
    return [...this.all('review')].map((r) => ({ id: r.id, done: num(r.f.done?.[0]) || null })).sort((a, b) => b.id.slice(2).localeCompare(a.id.slice(2)))
  }
  get firstWeekday() { const v = this.get('settings', 'weekStart'); return typeof v === 'number' ? v : 1 }

  /** The one thing worth a nudge now, most basic first. */
  nudge(today: Day): { kind: 'month' | 'day' | 'week' | 'conflict'; count: number; id?: string } | null {
    const month = monthOf(today)
    const day = this.leftOpen(today).length
    if (day) return { kind: 'day', count: day }
    const waiting = this.waitingFor(month).length + this.leftInMonths(month).length
    if (waiting) return { kind: 'month', count: waiting }
    const clash = this.conflicts()[0]
    if (clash) return { kind: 'conflict', count: this.conflicts().length, id: clash.item }
    const last = addDays(weekStart(today, this.firstWeekday), -7)
    const wrote = this.items().some((i) => i.log >= 'd/' + last && i.log < 'd/' + addDays(last, 7))
    if (wrote && !this.review('w:' + last).done) return { kind: 'week', count: 0, id: 'w:' + last }
    return null
  }
  search(query: string): Item[] {
    const words = query.toLowerCase().split(/\s+/).filter(Boolean)
    if (!words.length) return []
    return this.items().filter((i) => { const t = (i.text + ' ' + i.body).toLowerCase(); return words.every((w) => t.includes(w)) })
      .sort((a, b) => b.created - a.created).slice(0, 100)
  }

  // ---- writing ----

  private put(id: string, f: Record<string, Value>, type = 'item'): Undo { return this.store.edit([{ id, type, f }]) }

  read(typed: string, today: Day, readDates = true): Captured { return capture(typed, today, readDates) }

  add(c: Captured, kind: Kind, from: string, today: Day, more: { keep?: boolean; star?: boolean; idea?: boolean; parent?: string } = {}): { id: string; at: Place; undo: Undo } {
    const at = place(c, from, today, more.keep)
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

  /** Migrates a bullet, and whatever is nested under it, to another page. */
  move(id: string, log: string, date?: Day | null): Undo {
    const item = this.item(id)
    if (!item) return () => {}
    const now = this.now()
    const kids = this.items().filter((i) => i.parent === id && i.log === item.log).sort(byOrder)
    const edits: Edit[] = []
    for (const [n, i] of [item, ...kids].entries()) {
      const f: Record<string, Value> = {}
      if (i.log !== log) {
        f.log = log
        f.order = now + n
        edits.push(this.mark(i.id, i.log, i.order, log, now))
      }
      if (n === 0) {
        if (date !== undefined) f.date = date
        // A plan for a day that has gone by means nothing on a new page. A deadline still does.
        else if (i.date && !i.by && log.startsWith('d/') && i.date !== log.slice(2)) f.date = null
        if (f.date === null) f.time = null
        if (i.parent && i.log !== log) f.parent = null
      }
      edits.push({ id: i.id, type: 'item', f })
    }
    return this.store.edit(edits)
  }
  /** Puts a bullet on a date: this month's go to that day, later ones to the future log. */
  schedule(id: string, date: Day, today: Day): Undo {
    const at = place({ date }, 'm/' + monthOf(today), today, false)
    return this.move(id, at.log, date === today ? null : date)
  }
  scheduleMonth(id: string, month: Month | 'someday', today: Day): Undo {
    return this.move(id, month === monthOf(today) ? 'm/' + month : 'f/' + month, null)
  }
  setDone(id: string, done: boolean): Undo { return this.put(id, done ? { done: this.now(), dropped: false } : { done: null }) }
  setDropped(id: string, dropped: boolean): Undo { return this.put(id, dropped ? { dropped: true, done: null } : { dropped: false }) }
  change(id: string, f: Partial<Record<'text' | 'body' | 'kind' | 'date' | 'time' | 'by' | 'star' | 'idea' | 'parent', Value>>): Undo { return this.put(id, f) }
  remove(id: string): Undo {
    const kids = this.items().filter((i) => i.parent === id)
    return this.store.edit([...kids.map((k) => ({ id: k.id, type: 'item', f: { parent: null } })), { id, type: 'item', f: { deleted: true } }])
  }
  /** Moves a bullet one place up or down among its neighbors on the page. */
  shift(id: string, by: -1 | 1): Undo {
    const item = this.item(id)
    if (!item) return () => {}
    const page = this.page(item.log)
    const row = (page.some((l) => l.item.id === id) ? page : (page.find((l) => l.children.some((c) => c.item.id === id))?.children ?? []))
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
    return this.store.edit([id, ...kids.map((k) => k.id)].map((k) => ({ id: k, type: 'item', f: { parent: above.item.id } })))
  }

  addCollection(title: string): string {
    const id = randomId()
    this.put(id, { title, order: this.now() }, 'collection')
    return id
  }
  changeCollection(id: string, f: { title?: string; archived?: boolean; deleted?: boolean }): Undo { return this.put(id, f, 'collection') }
  addHabit(name: string, goal: number): string {
    const id = randomId()
    this.put(id, { name, goal, order: this.now(), created: this.now() }, 'habit')
    return id
  }
  changeHabit(id: string, f: { name?: string; goal?: number; archived?: boolean; deleted?: boolean }): Undo { return this.put(id, f, 'habit') }
  tick(habit: string, date: Day, on: boolean): Undo { return this.put(`tick:${habit}:${date}`, { habit, date, on }, 'tick') }
  answer(review: string, n: number, text: string): Undo { return this.put(review, { ['a' + (n + 1)]: text }, 'review') }
  finishReview(id: string, done = true): Undo { return this.put(id, { done: done ? this.now() : null }, 'review') }
  setFirstWeekday(day: number): Undo { return this.put('settings', { weekStart: day }, 'settings') }
  settle(c: Conflict, useOther: boolean): Undo {
    const edits: Edit[] = [{ id: c.id, type: 'conflict', f: { resolved: true } }]
    const type = this.rec(c.item)?.type
    if (useOther && type) edits.unshift({ id: c.item, type, f: { [c.field]: c.value } })
    return this.store.edit(edits)
  }
}

export const nextMonths = (today: Day, n: number) => Array.from({ length: n }, (_, i) => addMonths(monthOf(today), i + 1))
