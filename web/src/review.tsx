import { useState } from 'preact/hooks'
import {
  addDays,
  addMonths,
  dayLabel,
  dayOf,
  daysIn,
  isDay,
  isMonth,
  longDay,
  monthName,
  weekRange,
  weekTitle,
} from './core/dates'
import { dayOn, type Item } from './core/journal'
import { plainLine, Row } from './item'
import { Turn } from './pages'
import { Step as Turner } from './picker'
import { Sorter } from './sorter'
import { go, journal, say, today } from './state'
import { Glyph, Link } from './ui'

export const PROMPTS = {
  w: ['What went well?', 'What got in the way?', 'What matters most next week?', 'Anything else'],
  m: ['What am I glad I did?', 'What do I want to stop carrying?', 'What matters most next month?', 'Anything else'],
}
export function reviewName(id: string): string {
  const p = id.slice(2)
  return id[0] === 'm' ? monthName(p) : `Week of ${longDay(p).split(', ')[1]}`
}
const link = (id: string) => '/review/' + id.replace(':', '/')

/** What still has to be done, if anything, and then every review there is. */
export function ReviewHome() {
  const now = today.value
  const open = journal.leftOpen(now).length
  return (
    <section class="page">
      <header>
        <h1>Review</h1>
      </header>
      {open > 0 && (
        <Link to="/migrate" class="nudge">
          <Glyph name="migrated" />
          <span>
            {open} open {open === 1 ? 'task' : 'tasks'} from earlier days
          </span>
          <strong>Migrate</strong>
        </Link>
      )}
      {journal.dueReviews(now).map((id) => (
        <Link key={id} to={link(id)} class="nudge">
          <Glyph name="migrated" />
          <span>{id[0] === 'm' ? monthName(id.slice(2)).split(' ')[0] : 'Last week'} is ready to look back on</span>
          <strong>Review</strong>
        </Link>
      ))}
      <AllReviews />
    </section>
  )
}

/** A year of reviews at a time, newest month first: the month itself, then the weeks that start in it. */
function AllReviews() {
  const months = journal.reviewMonths(today.value)
  const [first, last] = [+months[months.length - 1].month.slice(0, 4), +months[0].month.slice(0, 4)]
  const [picked, setYear] = useState(last)
  const year = Math.min(last, Math.max(first, picked))
  const cell = (id: string, text: string) => {
    const state = journal.reviewState(id)
    return (
      <Link
        key={id}
        to={link(id)}
        class={'cell' + (state === 'done' ? ' filled' : '')}
        aria-label={`${reviewName(id)}, ${state === 'done' ? 'reviewed' : state ? 'begun' : 'not reviewed'}`}
      >
        {text}
      </Link>
    )
  }
  return (
    <>
      <div class="picker-head">
        <h2 aria-live="polite">{year}</h2>
        {first < last && (
          <span class="turn">
            <Turner label="Previous year" off={year === first} onStep={() => setYear(year - 1)} />
            <Turner label="Next year" off={year === last} onStep={() => setYear(year + 1)} />
          </span>
        )}
      </div>
      <ul class="reviews" aria-label={`Reviews of ${year}`}>
        {months
          .filter((m) => +m.month.slice(0, 4) === year)
          .map(({ month, weeks }) => (
            <li key={month}>
              {cell('m:' + month, monthName(month).slice(0, 3))}
              <span>{weeks.map((w) => cell('w:' + w, weekRange(w)))}</span>
            </li>
          ))}
      </ul>
      <p class="quiet key">
        <i class="cell filled" />
        Reviewed
        <i class="cell" />
        Not reviewed
      </p>
    </>
  )
}

function Group({ title, items, hint }: { title: string; items: Item[]; hint: (i: Item) => string }) {
  const [all, setAll] = useState(false)
  if (!items.length) return null
  const shown = all ? items : items.slice(0, 8)
  return (
    <>
      <h3>
        {title} ({items.length})
      </h3>
      <ul class="rows">
        {shown.map((i) => (
          <Row key={i.id} line={plainLine(i)} hint={hint(i)} />
        ))}
      </ul>
      {items.length > shown.length && (
        <button type="button" class="link" onClick={() => setAll(true)}>
          Show all {items.length}
        </button>
      )}
    </>
  )
}

export function ReviewPage({ kind, period }: { kind: 'w' | 'm'; period: string }) {
  const now = today.value
  if (kind === 'w' ? !isDay(period) : !isMonth(period)) return <ReviewHome />
  const id = `${kind}:${period}`
  const days = kind === 'w' ? Array.from({ length: 7 }, (_, i) => addDays(period, i)) : daysIn(period)
  const [from, to] = [days[0], days[days.length - 1]]
  const next = addDays(to, 1)
  const nextTo =
    kind === 'w' ? addDays(next, 6) : addDays(addMonths(period, 1) + '-01', daysIn(addMonths(period, 1)).length - 1)
  const { answers, done } = journal.review(id)
  const finished = journal.finished(from, to, (ms) => dayOf(new Date(ms)))
  const events = journal.written('event', from, to)
  const ideas = journal.written('note', from, to).filter((i) => i.idea || i.star)
  const onDay = (i: Item) => dayLabel(dayOn(i)!, now)
  // On its last day the period is as good as over: what is still open then has to be decided on too.
  const closing = now === to
  const cutoff = now < to ? now : next
  const target = kind === 'm' ? addMonths(period, 1) : undefined
  const find = () =>
    kind === 'w'
      ? journal.leftOpen(cutoff)
      : [...journal.leftOpen(cutoff), ...journal.leftInMonths(target!), ...journal.waitingFor(target!)]
  const ahead = journal.comingUp(next > now ? next : now, nextTo)
  const habits = journal.habits()
  const shift = (n: number) => `/review/${kind}/${kind === 'w' ? addDays(period, 7 * n) : addMonths(period, n)}`
  const wrote = done ? PROMPTS[kind].map((q, n) => [q, answers[n].trim()]).filter(([, a]) => a) : []
  let step = 0
  const Step = ({ children }: { children: string }) => (
    <h2 class="step">
      <span>{++step}</span>
      {children}
    </h2>
  )
  return (
    <section class="page">
      <header>
        <h1 aria-label={reviewName(id)}>{kind === 'w' ? weekTitle(period) : monthName(period)}</h1>
        <Turn back={shift(-1)} next={to < now ? shift(1) : undefined} label={kind === 'w' ? 'week' : 'month'} />
        <p class="quiet under">
          {done && <span>Reviewed {dayLabel(dayOf(new Date(done)), now)}</span>}
          <Link to="/review">All reviews</Link>
        </p>
      </header>
      {wrote.length > 0 && (
        <dl class="wrote" aria-label="What you wrote">
          {wrote.map(([q, a]) => (
            <div key={q}>
              <dt>{q}</dt>
              <dd>{a}</dd>
            </div>
          ))}
        </dl>
      )}

      <Step>Look back</Step>
      {!finished.length && !events.length && !ideas.length && (
        <p class="empty">Nothing was finished or logged in this time.</p>
      )}
      <Group title="Finished" items={finished} hint={() => ''} />
      <Group title="Events" items={events} hint={onDay} />
      <Group title="Ideas and starred notes" items={ideas} hint={onDay} />

      <Step>{kind === 'w' ? 'Decide what comes along' : `Set up ${monthName(target!).split(' ')[0]}`}</Step>
      <Sorter key={id} find={find} month={target} onto={closing ? next : now} done="No open tasks left behind." />

      {habits.length > 0 && (
        <>
          <Step>Habits</Step>
          <ul class="tally">
            {habits.map((h) => {
              const n = journal.ticks(h.id, days)
              const goal = kind === 'w' ? h.goal : Math.round((h.goal * days.length) / 7)
              return (
                <li key={h.id}>
                  <span>{h.name}</span>
                  {kind === 'w' && (
                    <span class="week-dots" aria-hidden="true">
                      {days.map((d) => (
                        <Glyph key={d} name={journal.ticked(h.id, d) ? 'done' : 'task'} />
                      ))}
                    </span>
                  )}
                  <small>
                    {n} of {goal} days
                  </small>
                </li>
              )
            })}
          </ul>
        </>
      )}

      <Step>Look ahead</Step>
      {ahead.length ? (
        <ul class="rows">
          {ahead.map((i) => (
            <Row key={i.id} line={plainLine(i)} />
          ))}
        </ul>
      ) : (
        <p class="empty">Nothing dated {kind === 'w' ? 'in the next week' : 'next month'} yet.</p>
      )}

      <Step>Reflect</Step>
      {PROMPTS[kind].map((q, n) => (
        <label class="field" key={q}>
          {q}
          <textarea
            rows={3}
            value={answers[n]}
            onChange={(e) => {
              if (e.currentTarget.value !== answers[n]) journal.answer(id, n, e.currentTarget.value)
            }}
          />
          {journal
            .conflicts(id)
            .filter((c) => c.field === 'a' + (n + 1))
            .map((c) => (
              <span class="clash" key={c.id}>
                Written on another device: “{c.value}”
                <button type="button" onClick={() => journal.settle(c, true)}>
                  Use it
                </button>
                <button type="button" onClick={() => journal.settle(c, false)}>
                  Leave it
                </button>
              </span>
            ))}
        </label>
      ))}
      <button
        type="button"
        class="primary wide"
        onClick={() => {
          if (done) {
            journal.finishReview(id, false)
            return
          }
          say('Review done', journal.finishReview(id))
          go('/')
        }}
      >
        {done ? 'Open this review again' : 'Finish review'}
      </button>
    </section>
  )
}
