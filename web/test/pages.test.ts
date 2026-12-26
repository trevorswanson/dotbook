// Where entries show: the shared cases, then thousands of random edits that must never break the rules.
import { describe, expect, it } from 'vitest'
import spec from '../../spec/journal.json'
import type { Kind } from '../src/core/capture'
import { Clock } from '../src/core/clock'
import { addDays, type Day, monthOf, monthWeeks, weekRange } from '../src/core/dates'
import { MemoryDisk } from '../src/core/disk'
import { type Item, Journal, type Line, type Undo, type When } from '../src/core/journal'
import { Store } from '../src/core/store'
import { dice, randomEdit, rules } from './rules'

class Book {
  wall = Date.parse('2026-12-25T12:00:00Z')
  today: Day = spec.today
  journal = new Journal(new Store(new Clock('test', () => ++this.wall), new MemoryDisk()), () => ++this.wall)
  undo: Undo = () => {}
  private log(l: string) {
    return l.startsWith('c/') ? 'c/' + this.journal.collections().find((c) => c.title === l.slice(2))!.id : l
  }
  private id(text: string) {
    return this.journal.items().find((i) => i.text === text)!.id
  }
  do([what, a, b, c, d]: any[]) {
    const j = this.journal
    const now = this.today
    const run: Record<string, () => Undo | undefined> = {
      add: () => j.add(j.read(c, now), b as Kind, this.log(a), now, d ?? {}).undo,
      raw: () =>
        j.store.edit([{ id: a, type: 'item', f: { text: a, kind: b, log: c, date: d, order: 1, created: 1 } }]),
      when: () => j.setWhen(this.id(a), b as When, now),
      move: () => j.move(this.id(a), this.log(b), now),
      schedule: () => (b.length === 10 ? j.schedule(this.id(a), b, now) : j.scheduleMonth(this.id(a), b, now)),
      kind: () => j.setKind(this.id(a), b, now),
      done: () => j.setDone(this.id(a), b),
      drop: () => j.setDropped(this.id(a), b),
      remove: () => j.remove(this.id(a)),
      nest: () => j.nest(this.id(a), b),
      shift: () => j.shift(this.id(a), b),
      collection: () => {
        j.addCollection(a)
      },
      review: () => j.finishReview(a),
      today: () => {
        this.today = a
      },
      undo: () => {
        this.undo()
      },
    }
    this.undo = run[what]() ?? (() => {})
  }
  private words = (i: Item) => (i.done ? 'x ' : i.dropped ? '~ ' : '') + i.text
  private lines = (ls: Line[], indent = ''): string[] =>
    ls.flatMap((l) => [
      indent + (l.sign ? (l.sign === 'migrated' ? '> ' : '< ') : '') + this.words(l.item),
      ...this.lines(l.children, '  '),
    ])
  see(what: string): unknown {
    const [view, a, b] = what.split(' ')
    const j = this.journal
    const also = (l: Item[]) => l.map((i) => '@ ' + this.words(i))
    if (view === 'day') {
      const p = j.dayPage(a, this.today)
      return [...also(p.also), ...this.lines(p.lines)]
    }
    if (view === 'month') {
      const p = j.monthPage(a)
      const days = [...p.days].filter(([, l]) => l.length).map(([d, l]) => [String(+d.slice(8)), l.map(this.words)])
      return { ...Object.fromEntries(days), ...(p.list.length && { list: this.lines(p.list) }) }
    }
    if (view === 'future')
      return Object.fromEntries(
        j
          .futurePage(this.today)
          .map((s) => [s.month, [...this.lines(s.lines), ...also(s.also)]])
          .filter(([, l]) => l.length),
      )
    if (view === 'left') return j.leftOpen(this.today).map(this.words)
    if (view === 'waiting') return j.waitingFor(monthOf(this.today)).map(this.words)
    if (view === 'nudge') {
      const n = j.nudge(this.today)
      return n && `${n.kind} ${n.count}`
    }
    if (view === 'due') return j.dueReviews(this.today)
    if (view === 'events') return j.written('event', a, b).map(this.words)
    if (view === 'ahead') return j.comingUp(a, b).map(this.words)
    if (view === 'item') return { ...j.item(this.id(what.slice(5))) }
    return this.lines(j.page(this.log(what)))
  }
}

describe('where entries show', () => {
  for (const c of spec.cases)
    it(c.name, () => {
      const b = new Book()
      for (const step of c.do) b.do(step)
      for (const [what, want] of Object.entries(c.see)) {
        const got = b.see(what) as any
        if (what.startsWith('item ')) {
          const w = { ...(want as any) }
          if (w.log?.startsWith('c/')) {
            expect(got.log.slice(0, 2)).toBe('c/')
            delete w.log
          }
          expect(got, what).toMatchObject(w)
        } else expect(got, what).toEqual(want)
      }
    })
})

describe('looking back', () => {
  const at = (first = 1) => {
    const j = new Book().journal
    j.setFirstWeekday(first)
    return j
  }
  it('starts at the first page and offers no week to come', () => {
    const j = at()
    expect(j.reviewMonths('2026-12-25')).toEqual([
      { month: '2026-12', weeks: ['2026-12-07', '2026-12-14', '2026-12-21'] },
    ])
    j.add(j.read('Older', '2026-11-20'), 'note', 'd/2026-11-20', '2026-11-20')
    expect(j.reviewMonths('2026-12-25').map((m) => m.month)).toEqual(['2026-12', '2026-11'])
  })
  it('has the week that began last month, on the first days of a month', () => {
    expect(at().reviewMonths('2027-01-02')).toEqual([
      { month: '2027-01', weeks: [] },
      { month: '2026-12', weeks: ['2026-12-07', '2026-12-14', '2026-12-21', '2026-12-28'] },
    ])
  })
  it('keeps reviews from when weeks began on another day, and tells begun from done', () => {
    const j = at(0)
    j.finishReview('w:2026-12-07')
    j.answer('w:2026-12-13', 0, 'Well')
    j.answer('w:2026-12-14', 0, '')
    expect(j.reviewMonths('2026-12-25')[0].weeks).toEqual(['2026-12-06', '2026-12-07', '2026-12-13', '2026-12-20'])
    expect(['w:2026-12-07', 'w:2026-12-13', 'w:2026-12-14'].map((id) => j.reviewState(id))).toEqual([
      'done',
      'begun',
      null,
    ])
  })
  it('lays a month out in weeks', () => {
    expect(monthWeeks('2027-02', 1)).toHaveLength(4)
    expect(monthWeeks('2027-03', 0)[0]).toEqual([
      null,
      '2027-03-01',
      '2027-03-02',
      '2027-03-03',
      '2027-03-04',
      '2027-03-05',
      '2027-03-06',
    ])
    expect(weekRange('2026-12-28')).toBe('28–3')
  })
})

const state = (j: Journal) => JSON.stringify([...j.items()].sort((a, b) => (a.id < b.id ? -1 : 1)))

describe('whatever you do', () => {
  it('every entry shows once where it belongs, and every step can be undone', () => {
    for (let seed = 1; seed <= 150; seed++) {
      const b = new Book()
      const d = dice(seed)
      b.journal.addCollection('One')
      b.journal.addCollection('Two')
      for (let n = 0; n < 60; n++) {
        const before = state(b.journal)
        const undo = randomEdit(b.journal, b.today, d, n)
        if (d.next() < 0.3) {
          undo()
          expect(state(b.journal), `seed ${seed}, step ${n}, undone`).toBe(before)
        } else if (d.next() < 0.05) b.today = addDays(b.today, d.pick([1, 1, 7, 35]))
        const wrong = rules(b.journal, b.today)
        if (wrong.length) throw new Error(`seed ${seed}, step ${n}: ${wrong.slice(0, 3).join('\n')}\nbefore: ${before}`)
      }
    }
  })
})

// The server writes the same pages as Markdown but has none of the buttons, so its tests start from what each case leaves
// behind. After changing a case, write the file again with: npm test -- -u
it('spec/records.json holds the records of every case', async () => {
  const cases = spec.cases.map((c) => {
    const b = new Book()
    for (const step of c.do) b.do(step)
    const recs = [...b.journal.store.recs.values()]
    const plain = recs.map((r) =>
      JSON.stringify({ id: r.id, type: r.type, f: Object.fromEntries(Object.entries(r.f).map(([k, [v]]) => [k, v])) }),
    )
    const made = recs.filter((r) => /^[0-9a-z]{14}$/.test(r.id)) // random ids, so number them
    const stable = made.reduce((s, r, n) => s.replaceAll(r.id, 'r' + (n + 1)), plain.join(', '))
    return `  {"name": ${JSON.stringify(c.name)}, "today": "${b.today}", "records": [${stable}]}`
  })
  await expect(`[\n${cases.join(',\n')}\n]\n`).toMatchFileSnapshot('../../spec/records.json')
})
