import { useLayoutEffect, useRef, useState } from 'preact/hooks'
import { pageName } from './capture'
import { type Day, dayLabel, type Month, monthName, monthOf } from './core/dates'
import type { Item, Undo } from './core/journal'
import { type Act, ScheduleSheet, whenLabel } from './item'
import { CollectionSheet } from './later'
import { journal, opened, say, today } from './state'
import { Glyph, typing } from './ui'

/**
 * Migration: one bullet at a time, one decision each. Every decision has a key and can be undone. `onto` is the day that
 * bullets are carried to: today, or tomorrow when today is what is being closed.
 */
export function Sorter({
  find,
  month,
  onto = today.value,
  done,
}: {
  find: () => Item[]
  month?: Month
  onto?: Day
  done: string
}) {
  const now = today.value
  const target = month ?? monthOf(onto)
  const [skipped, setSkipped] = useState<string[]>([])
  const [count, setCount] = useState(0)
  const [asking, setAsking] = useState<'later' | 'collection' | null>(null)
  const [back, setBack] = useState<Undo | null>(null)
  const queue = find().filter((i) => !skipped.includes(i.id))
  const item = queue[0]

  const act: Act = (what, run) => {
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
  const moveTo = (log: string) => act(`Moved to ${pageName(log, now)}`, () => journal.move(item.id, log, now))
  const choices = !item
    ? []
    : [
        ...(target === monthOf(onto)
          ? [
              {
                key: 't',
                name: dayLabel(onto, now),
                run: () =>
                  act(`Moved to ${dayLabel(onto, now).toLowerCase()}`, () => journal.move(item.id, 'd/' + onto, now)),
              },
            ]
          : []),
        ...(item.date &&
        !item.by &&
        item.log !== 'd/' + item.date &&
        item.date !== onto &&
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
                run: () => moveTo('m/' + target),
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
          <button type="button" onClick={() => moveTo('c/' + home.id)}>
            Back to {home.title}
          </button>
        )}
        <button type="button" class="skip" onClick={() => setSkipped([...skipped, item.id])}>
          Skip for now
        </button>
      </div>
      {asking === 'later' && <ScheduleSheet id={item.id} act={act} onClose={() => setAsking(null)} />}
      {asking === 'collection' && <CollectionSheet onClose={() => setAsking(null)} onPick={(c) => moveTo('c/' + c)} />}
    </section>
  )
}
