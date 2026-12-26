import { useLayoutEffect, useRef, useState } from 'preact/hooks'
import { pageName } from './capture'
import { addMonths, dayLabel, type Month, monthName, monthOf } from './core/dates'
import type { Item, Undo } from './core/journal'
import { whenLabel } from './item'
import { CollectionSheet, LaterSheet } from './later'
import { journal, opened, say, today } from './state'
import { Glyph, typing } from './ui'

/** Migration: one bullet at a time, one decision each. Every decision has a key and can be undone. */
export function Sorter({ find, month, done }: { find: () => Item[]; month?: Month; done: string }) {
  const now = today.value
  const target = month ?? monthOf(now)
  const [skipped, setSkipped] = useState<string[]>([])
  const [count, setCount] = useState(0)
  const [asking, setAsking] = useState<'later' | 'collection' | null>(null)
  const [back, setBack] = useState<Undo | null>(null)
  const queue = find().filter((i) => !skipped.includes(i.id))
  const item = queue[0]

  const act = (what: string, run: () => Undo) => {
    const undo = run()
    const all = () => {
      undo()
      setCount((n) => n - 1)
      setBack(null)
    }
    setCount((n) => n + 1)
    setBack(() => all)
    setAsking(null)
    say(what, all)
  }
  const choices = !item
    ? []
    : [
        ...(target === monthOf(now)
          ? [
              {
                key: 't',
                name: 'Today',
                run: () => act('Moved to today', () => journal.move(item.id, 'd/' + now, now)),
              },
            ]
          : []),
        ...(item.date &&
        !item.by &&
        item.log !== 'd/' + item.date &&
        (item.date > now || (item.date < now && item.kind !== 'task'))
          ? [
              {
                key: 'p',
                name: dayLabel(item.date, now),
                run: () =>
                  act(`Put on ${dayLabel(item.date!, now)}`, () => journal.move(item.id, 'd/' + item.date, now)),
              },
            ]
          : []),
        ...(item.log !== 'm/' + target && (item.by || !item.date || monthOf(item.date) !== target)
          ? [
              {
                key: 'm',
                name: `${monthName(target).split(' ')[0]} tasks`,
                run: () =>
                  act(`Moved to ${pageName('m/' + target, now)}`, () => journal.move(item.id, 'm/' + target, now)),
              },
            ]
          : []),
        { key: 's', name: 'Schedule…', run: () => setAsking('later') },
        { key: 'c', name: 'Collection…', run: () => setAsking('collection') },
        ...(item.kind === 'task'
          ? [{ key: 'x', name: 'Already done', run: () => act('Done', () => journal.setDone(item.id, true)) }]
          : []),
        { key: 'd', name: 'Drop', run: () => act('Dropped', () => journal.setDropped(item.id, true)) },
      ]
  // Always the choices for the bullet on screen, even for keys pressed in quick succession.
  const latest = useRef({ back, choices })
  latest.current = { back, choices }
  useLayoutEffect(() => {
    // with the first card, or a key pressed at once would be lost
    const key = (e: KeyboardEvent) => {
      if (e.metaKey || e.ctrlKey || e.altKey || typing() || opened.value) return
      const { back, choices } = latest.current
      if (e.key === 'z' && back) {
        back()
        return
      }
      const c = choices.find((c) => c.key === e.key)
      if (c) {
        e.preventDefault()
        c.run()
      }
    }
    addEventListener('keydown', key)
    return () => removeEventListener('keydown', key)
  }, [])

  if (!item) {
    return (
      <div class="sorted">
        <p>
          {done}
          {count > 0 && ` ${count === 1 ? 'One decision' : count + ' decisions'} made.`}
        </p>
        {skipped.length > 0 && (
          <button type="button" onClick={() => setSkipped([])}>
            Go back to the {skipped.length} you skipped
          </button>
        )}
      </div>
    )
  }
  const moved = journal.timesMoved(item.id)
  const home = journal.cameFrom(item.id)
  return (
    <section class="sorter" aria-label="Migration">
      <p class="quiet">{queue.length === 1 ? 'Last one' : `${queue.length} to go`}</p>
      <div class="card" key={item.id}>
        <Glyph name={item.kind} />
        <div>
          <button
            type="button"
            class="card-text"
            onClick={() => {
              opened.value = item.id
            }}
          >
            {item.text}
          </button>
          <p class="quiet">{[pageName(item.log, now), whenLabel(item, now)].filter(Boolean).join(' · ')}</p>
          {moved >= 2 && <p class="moved">Moved {moved} times. Still worth writing down again?</p>}
        </div>
      </div>
      <div class="decide">
        {choices.map((c) => (
          <button key={c.key} type="button" onClick={c.run}>
            {c.name}
            <kbd>{c.key.toUpperCase()}</kbd>
          </button>
        ))}
        {home && (
          <button
            type="button"
            onClick={() => act(`Moved to ${home.title}`, () => journal.move(item.id, 'c/' + home.id, now))}
          >
            Back to {home.title}
          </button>
        )}
        <button type="button" class="skip" onClick={() => setSkipped([...skipped, item.id])}>
          Skip for now
        </button>
      </div>
      {asking === 'later' && (
        <LaterSheet
          title="Schedule"
          onClose={() => setAsking(null)}
          onPick={(p) =>
            act(`Moved to ${p.date ? dayLabel(p.date, now) : pageName('f/' + p.month, now)}`, () =>
              p.date ? journal.schedule(item.id, p.date, now) : journal.scheduleMonth(item.id, p.month!, now),
            )
          }
        />
      )}
      {asking === 'collection' && (
        <CollectionSheet
          onClose={() => setAsking(null)}
          onPick={(c) => act(`Moved to ${pageName('c/' + c, now)}`, () => journal.move(item.id, 'c/' + c, now))}
        />
      )}
    </section>
  )
}

export const nextMonth = (m: Month) => addMonths(m, 1)
