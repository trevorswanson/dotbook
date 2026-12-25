import { Capture } from './capture'
import { addDays, addMonths, dayLabel, dayOf, daysIn, isDay, isMonth, longDay, monthName, monthOf, weekStart } from './core/dates'
import type { Item } from './core/journal'
import { plainLine, Row } from './item'
import { Sorter } from './sorter'
import { go, journal, say, today, version } from './state'
import { Glyph, Link } from './ui'
import { useState } from 'preact/hooks'

export const PROMPTS = {
  w: ['What went well?', 'What got in the way?', 'What matters most next week?', 'Anything else'],
  m: ['What am I glad I did?', 'What do I want to stop carrying?', 'What matters most next month?', 'Anything else'],
}
export function reviewName(id: string): string {
  const p = id.slice(2)
  return id[0] === 'm' ? monthName(p) : `Week of ${longDay(p).split(', ')[1]}`
}
const link = (id: string) => '/review/' + id.replace(':', '/')

export function ReviewHome() {
  void version.value
  const now = today.value
  const week = weekStart(now, journal.firstWeekday)
  const offer = [`w:${week}`, `w:${addDays(week, -7)}`, `m:${monthOf(now)}`, `m:${addMonths(monthOf(now), -1)}`]
  const past = journal.reviews().filter((r) => !offer.includes(r.id))
  const titles = ['This week', 'Last week', 'This month', 'Last month']
  const row = (id: string, title?: string) => {
    const { done } = journal.review(id)
    return <Link key={id} to={link(id)}><span>{title && <strong>{title}</strong>} {reviewName(id)}</span><small>{done ? `Done ${dayLabel(dayOf(new Date(done)), now)}` : ''}</small></Link>
  }
  const open = journal.leftOpen(now).length
  return (
    <section class="page">
      <header><h1>Review</h1></header>
      <h2>Daily migration</h2>
      <div class="list"><Link to="/migrate"><span>{open ? `${open} open ${open === 1 ? 'task' : 'tasks'} from earlier days` : 'Earlier days are settled'}</span></Link></div>
      <h2>Look back and ahead</h2>
      <div class="list">{offer.map((id, i) => row(id, titles[i]))}</div>
      {past.length > 0 && <><h2>Earlier reviews</h2><div class="list">{past.map((r) => row(r.id))}</div></>}
    </section>
  )
}

function Group({ title, items, hint }: { title: string; items: Item[]; hint: (i: Item) => string }) {
  const [all, setAll] = useState(false)
  if (!items.length) return null
  const shown = all ? items : items.slice(0, 8)
  return (
    <>
      <h3>{title} ({items.length})</h3>
      <ul class="rows">{shown.map((i) => <Row key={i.id} line={plainLine(i)} hint={hint(i)} />)}</ul>
      {items.length > shown.length && <button type="button" class="link" onClick={() => setAll(true)}>Show all {items.length}</button>}
    </>
  )
}

export function ReviewPage({ kind, period }: { kind: 'w' | 'm'; period: string }) {
  void version.value
  const now = today.value
  if (kind === 'w' ? !isDay(period) : !isMonth(period)) return <ReviewHome />
  const id = `${kind}:${period}`
  const days = kind === 'w' ? Array.from({ length: 7 }, (_, i) => addDays(period, i)) : daysIn(period)
  const [from, to] = [days[0], days[days.length - 1]]
  const next = addDays(to, 1)
  const nextTo = kind === 'w' ? addDays(next, 6) : addDays(addMonths(period, 1) + '-01', daysIn(addMonths(period, 1)).length - 1)
  const { answers, done } = journal.review(id)
  const finished = journal.finished(from, to, (ms) => dayOf(new Date(ms)))
  const events = journal.written('event', from, to)
  const ideas = journal.written('note', from, to).filter((i) => i.idea || i.star)
  const onDay = (i: Item) => (i.log.startsWith('d/') ? dayLabel(i.log.slice(2), now) : '')
  const cutoff = next < now ? next : now
  const target = kind === 'm' ? addMonths(period, 1) : undefined
  const find = () => kind === 'w' ? journal.leftOpen(cutoff)
    : [...journal.leftOpen(cutoff), ...journal.leftInMonths(target!), ...journal.waitingFor(target!)]
  const ahead = journal.comingUp(next > now ? next : now, nextTo)
  const habits = journal.habits()
  let step = 0
  const Step = ({ children }: { children: string }) => <h2 class="step"><span>{++step}</span>{children}</h2>
  return (
    <section class="page">
      <header><div><h1>{reviewName(id)}</h1><p class="quiet">{done ? `Reviewed ${dayLabel(dayOf(new Date(done)), now)}` : <Link to="/review">All reviews</Link>}</p></div></header>

      <Step>Look back</Step>
      {!finished.length && !events.length && !ideas.length && <p class="empty">Nothing was finished or logged in this time.</p>}
      <Group title="Finished" items={finished} hint={() => ''} />
      <Group title="Events" items={events} hint={onDay} />
      <Group title="Ideas and starred notes" items={ideas} hint={onDay} />

      <Step>{kind === 'w' ? 'Decide what comes along' : `Set up ${monthName(target!).split(' ')[0]}`}</Step>
      <Sorter key={id} find={find} month={target} done="No open tasks left behind." />

      {habits.length > 0 && <>
        <Step>Habits</Step>
        <ul class="tally">
          {habits.map((h) => {
            const n = journal.ticks(h.id, days)
            const goal = kind === 'w' ? h.goal : Math.round((h.goal * days.length) / 7)
            return (
              <li key={h.id}><span>{h.name}</span>
                {kind === 'w' && <span class="week-dots" aria-hidden="true">{days.map((d) => <Glyph key={d} name={journal.ticked(h.id, d) ? 'done' : 'task'} />)}</span>}
                <small>{n} of {goal} days</small></li>
            )
          })}
        </ul>
      </>}

      <Step>Look ahead</Step>
      {ahead.length ? <ul class="rows">{ahead.map((i) => <Row key={i.id} line={plainLine(i)} />)}</ul> : <p class="empty">Nothing dated {kind === 'w' ? 'in the next week' : 'next month'} yet.</p>}

      <Step>Reflect</Step>
      {PROMPTS[kind].map((q, n) => (
        <label class="field" key={q}>{q}
          <textarea rows={3} value={answers[n]} onChange={(e) => { if (e.currentTarget.value !== answers[n]) journal.answer(id, n, e.currentTarget.value) }} />
          {journal.conflicts(id).filter((c) => c.field === 'a' + (n + 1)).map((c) => (
            <span class="clash" key={c.id}>Written on another device: “{c.value}”
              <button type="button" onClick={() => journal.settle(c, true)}>Use it</button>
              <button type="button" onClick={() => journal.settle(c, false)}>Leave it</button></span>
          ))}
        </label>
      ))}
      <button type="button" class="primary wide" onClick={() => {
        if (done) { journal.finishReview(id, false); return }
        say('Review done', journal.finishReview(id))
        go('/')
      }}>{done ? 'Open this review again' : 'Finish review'}</button>
      {kind === 'w' && <Capture key={id} from={'d/' + now} />}
    </section>
  )
}
