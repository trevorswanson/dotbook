// What always holds for the pages, and random edits to try to break it.
import { addDays, monthOf, type Day } from '../src/core/dates'
import type { Item, Journal, Line, Undo } from '../src/core/journal'

const flat = (lines: Line[]) => lines.flatMap((l) => [l, ...l.children])

/** What must hold after any edits at all. merged is after two devices changed the same things, when only what shows is certain. */
export function rules(j: Journal, today: Day, merged = false): string[] {
  const wrong: string[] = []
  const say = (ok: boolean, i: Item, what: string) => {
    if (!ok) wrong.push(`${what}: ${JSON.stringify(i)}`)
  }
  const items = j.items()
  const count = (ids: string[], id: string) => ids.filter((x) => x === id).length
  const future = j.futurePage(today)
  const inFuture = future.flatMap((s) => [
    ...flat(s.lines)
      .filter((l) => !l.sign)
      .map((l) => l.item.id),
    ...s.also.map((i) => i.id),
  ])
  for (const s of future) {
    const ids = [...flat(s.lines).map((l) => l.item.id), ...s.also.map((i) => i.id)]
    if (new Set(ids).size !== ids.length) wrong.push('twice in future ' + s.month)
  }
  for (const s of future)
    for (const l of flat(s.lines))
      if (l.sign && !l.item.dropped && inFuture.includes(l.item.id))
        wrong.push(`a mark in ${s.month} for what is still in the future log`)
  const months = new Map(
    [
      ...new Set(
        items
          .flatMap((i) => [i.date?.slice(0, 7), i.log.slice(2, 9)])
          .filter((m) => m && /^\d{4}-\d\d$/.test(m)) as string[],
      ),
    ].map((m) => {
      const p = j.monthPage(m)
      return [
        m,
        {
          days: p.days,
          ids: [...[...p.days.values()].flat().map((i) => i.id), ...flat(p.list).map((l) => l.item.id)],
          list: flat(p.list),
        },
      ]
    }),
  )
  for (const [m, p] of months) if (new Set(p.ids).size !== p.ids.length) wrong.push('twice in month ' + m)
  const days = new Map(
    [
      ...new Set([
        today,
        ...(items.flatMap((i) => [i.date, i.log.startsWith('d/') ? i.log.slice(2) : null]).filter(Boolean) as string[]),
      ]),
    ].map((d) => {
      const p = j.dayPage(d, today)
      return [
        d,
        {
          ids: [...p.also.map((i) => i.id), ...flat(p.lines).map((l) => l.item.id)],
          live: [
            ...p.also.map((i) => i.id),
            ...flat(p.lines)
              .filter((l) => !l.sign)
              .map((l) => l.item.id),
          ],
        },
      ]
    }),
  )
  for (const [d, p] of days) if (new Set(p.ids).size !== p.ids.length) wrong.push('twice on day ' + d)
  const filled = j.filled()
  for (const [d, p] of days)
    if (d !== today && filled.days.has(d) !== p.ids.length > 0) wrong.push(`the picker is wrong about ${d}`)
  for (const [m, p] of months) if (p.ids.length && !filled.months.has(m)) wrong.push(`the picker misses ${m}`)
  for (const i of items) {
    const [at, page] = [i.log[0], i.log.slice(2)]
    if (at === 'd') say(count(days.get(page)!.live, i.id) === 1, i, 'missing from its day')
    if (at === 'm') say(count(months.get(page)!.ids, i.id) === 1 || i.dropped, i, 'missing from its month')
    if (at === 'c')
      say(
        flat(j.page(i.log)).some((l) => l.item.id === i.id && !l.sign),
        i,
        'missing from its collection',
      )
    if (i.date && !i.dropped) {
      say(count(days.get(i.date)!.live, i.id) === 1, i, 'not on the day it is dated')
      const m = months.get(i.date.slice(0, 7))!
      say(
        m.days.get(i.date)!.some((x) => x.id === i.id),
        i,
        'not in the calendar',
      )
      say(!m.list.some((l) => l.item.id === i.id), i, 'in the calendar and in the list')
      if (monthOf(i.date) > monthOf(today))
        say(count(inFuture, i.id) === 1, i, 'dated ahead but not in the future log once')
    }
    if (at === 'f' && (page === 'someday' || page > monthOf(today)) && !i.dropped)
      say(count(inFuture, i.id) === 1, i, 'not in the future log once')
    say(count(inFuture, i.id) <= 1, i, 'more than once in the future log')
    if (merged) continue
    if (i.by) say(!!i.date && i.kind === 'task', i, 'due without a date')
    if (at === 'm' && i.date) say(i.by, i, 'dated but still in a month list')
  }
  return wrong
}

/** Small and repeatable, so that a failure can be run again from its number. */
export function dice(seed: number) {
  const next = () => {
    seed = (seed * 1664525 + 1013904223) >>> 0
    return seed / 2 ** 32
  }
  return { next, pick: <T>(l: readonly T[]): T => l[Math.floor(next() * l.length)] }
}
export function randomEdit(j: Journal, today: Day, d: ReturnType<typeof dice>, n: number): Undo {
  const day = () => addDays(today, d.pick([-40, -7, -2, -1, 0, 0, 1, 2, 5, 9, 30, 70, 400]))
  const log = () =>
    d.pick([
      'd/' + today,
      'd/' + today,
      'd/' + day(),
      'm/' + monthOf(day()),
      'f/' + monthOf(addDays(today, d.pick([32, 63, 400]))),
      'f/someday',
      ...j.collections().map((c) => 'c/' + c.id),
    ])
  const items = j.items()
  if (!items.length || d.next() < 0.25) {
    const c = {
      text: 'Entry ' + n,
      ...(d.next() < 0.5 && { date: day() }),
      ...(d.next() < 0.3 && { time: '09:00' }),
      ...(d.next() < 0.3 && { by: true }),
    }
    return j.add(c.by && !c.date ? { ...c, by: undefined } : c, d.pick(['task', 'event', 'note']), log(), today, {
      keep: d.pick([undefined, undefined, true, false]),
    }).undo
  }
  const i = d.pick(items)
  return d.pick([
    () =>
      j.setWhen(
        i.id,
        { date: d.next() < 0.25 ? null : day(), time: d.pick([null, '10:30']), by: d.next() < 0.3 },
        today,
      ),
    () =>
      j.setWhen(
        i.id,
        { date: d.next() < 0.25 ? null : day(), time: d.pick([null, '10:30']), by: d.next() < 0.3 },
        today,
      ),
    () =>
      j.move(
        i.id,
        d.pick([
          'd/' + today,
          'd/' + addDays(today, 1),
          'm/' + monthOf(today),
          ...j.collections().map((c) => 'c/' + c.id),
        ]),
        today,
      ),
    () => j.schedule(i.id, addDays(today, d.pick([0, 1, 5, 40])), today),
    () => j.scheduleMonth(i.id, d.pick([monthOf(today), monthOf(addDays(today, 32)), 'someday']), today),
    () => j.setKind(i.id, d.pick(['task', 'event', 'note']), today),
    () => j.setDone(i.id, d.next() < 0.6),
    () => j.setDropped(i.id, d.next() < 0.5),
    () => j.nest(i.id, d.next() < 0.7),
    () => j.shift(i.id, d.pick([-1, 1])),
    () => j.remove(i.id),
  ])()
}
