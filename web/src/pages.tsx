import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks'
import { Capture, pageName } from './capture'
import {
  addDays,
  addMonths,
  type Day,
  dateLine,
  dayLabel,
  daysIn,
  isDay,
  longDay,
  type Month,
  monthName,
  monthOf,
  weekday,
  weekdayName,
  weekStart,
} from './core/dates'
import type { Habit, Item } from './core/journal'
import { plainLine, Row, Rows, whenLabel } from './item'
import { Picker, ZoomTitle } from './picker'
import { Sorter } from './sorter'
import { go, journal, opened, returned, say, today } from './state'
import { useSwipe } from './swipe'
import { Choice, Glyph, Link, Sheet } from './ui'

/** The way to the page before and the one after, and between them the way to all of them. */
export function Turn({
  back,
  next,
  label,
  all,
  onAll,
}: {
  back: string
  next?: string
  label: string
  all?: string
  onAll?: () => void
}) {
  return (
    <span class="turn">
      <Link to={back} class="icon" aria-label={`Previous ${label}`}>
        <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
          <path d="M14.5 6l-6 6l6 6" />
        </svg>
      </Link>
      {all && (
        <button type="button" class="icon" aria-label={all} title={all} aria-haspopup="dialog" onClick={onAll}>
          <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
            <path d="M5 7h14v12H5zM5 11h14M9 4.5V8M15 4.5V8" />
          </svg>
        </button>
      )}
      {next && (
        <Link to={next} class="icon" aria-label={`Next ${label}`}>
          <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
            <path d="M9.5 6l6 6l-6 6" />
          </svg>
        </Link>
      )}
      {!next && <span class="icon" />}
    </span>
  )
}

/** Bullets that belong here by their date but live on another page, which the hint names. */
const Elsewhere = ({ items }: { items: Item[] }) => (
  <ul class="rows">
    {items.map((i) => (
      <Row key={i.id} line={plainLine(i)} hint={pageName(i.log, today.value)} />
    ))}
  </ul>
)

function Nudge() {
  const n = journal.nudge(today.value)
  if (!n) return null
  const month = monthName(monthOf(today.value)).split(' ')[0]
  if (n.kind === 'conflict')
    return (
      <button
        type="button"
        class="nudge"
        onClick={() => {
          opened.value = n.id!
        }}
      >
        <Glyph name="event" />
        <span>{n.count === 1 ? 'A bullet was' : `${n.count} bullets were`} changed on two devices</span>
        <strong>Look</strong>
      </button>
    )
  const [text, to, verb] = {
    day: [`${n.count} open ${n.count === 1 ? 'task' : 'tasks'} from earlier days`, '/migrate', 'Migrate'],
    month: [`${n.count} waiting for ${month}`, '/migrate/month', `Set up ${month}`],
    review: [
      `${n.id?.[0] === 'm' ? monthName(n.id.slice(2)).split(' ')[0] : 'Last week'} is ready to look back on`,
      '/review/' + n.id?.replace(':', '/'),
      'Review',
    ],
  }[n.kind]
  return (
    <Link to={to} class="nudge">
      <Glyph name="migrated" />
      <span>{text}</span>
      <strong>{verb}</strong>
    </Link>
  )
}

export function DayPage({ day }: { day: Day }) {
  const now = today.value
  const isToday = day === now
  const { also, lines } = journal.dayPage(day, now)
  const path = (d: Day) => (d === now ? '/' : '/day/' + d)
  const [far, setFar] = useState(false)
  useEffect(() => setFar(false), [day])
  const swipe = useSwipe((by) => go(path(addDays(day, by))))
  return (
    <div class="spread" {...swipe}>
      <section class="page turns">
        <header>
          <ZoomTitle title={weekdayName(day)} name={longDay(day)} onZoom={() => setFar(true)} />
          <Turn
            back={path(addDays(day, -1))}
            next={path(addDays(day, 1))}
            label="day"
            all="Calendar"
            onAll={() => setFar(true)}
          />
          <p class="quiet under">
            <span class="date">{dateLine(day, now)}</span>
            {!isToday && <Link to="/">Back to today</Link>}
          </p>
        </header>
        {isToday && <Nudge />}
        {also.length > 0 && (
          <>
            <h2>
              {!isToday ? 'Dated this day' : also.some((i) => i.date! < now) ? 'Dated today or due' : 'Dated today'}
            </h2>
            <Elsewhere items={also} />
          </>
        )}
        {also.length > 0 && lines.length > 0 && <h2>Log</h2>}
        <Rows
          lines={lines}
          empty={
            also.length
              ? undefined
              : isToday
                ? 'Nothing yet. Write a line below and press Task, Event or Note.'
                : 'Nothing on this page.'
          }
        />
        {day <= now && <HabitsToday day={day} />}
      </section>
      <aside class="page facing">
        <MonthBody month={monthOf(day)} compact />
      </aside>
      {far && (
        <Picker
          day={day}
          month={monthOf(day)}
          onClose={() => setFar(false)}
          onDay={(d) => {
            setFar(false)
            go(path(d))
          }}
        />
      )}
    </div>
  )
}

function HabitsToday({ day }: { day: Day }) {
  const habits = journal.habits()
  if (!habits.length) return null
  const from = weekStart(day, journal.firstWeekday)
  const week = Array.from({ length: 7 }, (_, i) => addDays(from, i))
  return (
    <>
      <h2>Habits</h2>
      <div class="habits">
        {habits.map((h) => {
          const on = journal.ticked(h.id, day)
          return (
            <button key={h.id} type="button" aria-pressed={on} onClick={() => journal.tick(h.id, day, !on)}>
              <Glyph name={on ? 'done' : 'task'} draw={on} />
              <span>{h.name}</span>
              <small>
                {journal.ticks(h.id, week)} of {h.goal} this week
              </small>
            </button>
          )
        })}
      </div>
    </>
  )
}

export function MonthPage({ month }: { month: Month }) {
  const ref = useRef<HTMLDivElement>(null)
  // This month opens with today a third of the way down.
  useLayoutEffect(() => {
    const now = ref.current!.querySelector('.calendar .now')
    if (now && !returned) scrollTo(0, scrollY + now.getBoundingClientRect().top - innerHeight / 3)
  }, [month])
  return (
    <div class="spread month" ref={ref}>
      <MonthBody month={month} />
    </div>
  )
}

function MonthBody({ month, compact }: { month: Month; compact?: boolean }) {
  const now = today.value
  const { days: cal, list: tasks } = journal.monthPage(month)
  const calendar = (
    <ol class="calendar">
      {[...cal]
        .filter(([d, list]) => !compact || list.length > 0 || d === now)
        .map(([d, list]) => (
          <li key={d} class={`${d === now ? 'now' : ''} ${weekday(d) === journal.firstWeekday ? 'week' : ''}`}>
            <Link to={d === now ? '/' : '/day/' + d} class="date" aria-label={longDay(d)}>
              {+d.slice(8)}
              <span>{weekdayName(d)[0]}</span>
            </Link>
            <div class="on-day">
              {list.map((i) => (
                <CalItem key={i.id} i={i} />
              ))}
            </div>
          </li>
        ))}
    </ol>
  )
  const [far, setFar] = useState(false)
  useEffect(() => setFar(false), [month])
  const heading = (
    <header>
      {compact ? (
        <h2 class="big">
          <Link to={'/month/' + month}>{monthName(month)}</Link>
        </h2>
      ) : (
        <>
          <ZoomTitle title={monthName(month).split(' ')[0]} name={monthName(month)} onZoom={() => setFar(true)} />
          <Turn
            back={'/month/' + addMonths(month, -1)}
            next={'/month/' + addMonths(month, 1)}
            label="month"
            all="All months"
            onAll={() => setFar(true)}
          />
          <p class="quiet under">
            <span class="date">{month.slice(0, 4)}</span>
            {month !== monthOf(now) && <Link to="/month">Back to this month</Link>}
          </p>
        </>
      )}
    </header>
  )
  if (compact)
    return (
      <>
        {heading}
        {calendar}
        <h2>Tasks for the month</h2>
        <Rows lines={tasks} empty="No tasks set for this month." />
      </>
    )
  return (
    <>
      <section class="page">
        {heading}
        {calendar}
      </section>
      <section class="page">
        <h2 class="big">Tasks for the month</h2>
        <Rows lines={tasks} empty="What do you want to get done this month?" />
        <HabitGrid month={month} />
      </section>
      {far && (
        <Picker
          month={month}
          onClose={() => setFar(false)}
          onMonth={(m) => {
            setFar(false)
            go(m === monthOf(now) ? '/month' : '/month/' + m)
          }}
        />
      )}
    </>
  )
}

function CalItem({ i }: { i: Item }) {
  const time = i.time ? whenLabel({ ...i, date: null, by: false }, today.value) : ''
  return (
    <button
      type="button"
      class={i.done ? 'done' : ''}
      onClick={() => {
        opened.value = i.id
      }}
    >
      <Glyph name={i.done && i.kind === 'task' ? 'done' : i.kind} />
      <span>
        {i.text}
        {time && <small> {time}</small>}
      </span>
    </button>
  )
}

function HabitGrid({ month }: { month: Month }) {
  const [editing, setEditing] = useState<Habit | 'new' | null>(null)
  const now = today.value
  const days = daysIn(month)
  const habits = journal.habits()
  const wrap = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    // opens at today too, with the last days before it
    const day = wrap.current?.querySelector<HTMLElement>('.now')
    if (day) wrap.current!.scrollLeft = day.offsetLeft - wrap.current!.clientWidth * 0.7
  }, [month])
  return (
    <>
      <h2>Habits</h2>
      {habits.length > 0 && (
        // biome-ignore lint/a11y/noNoninteractiveTabindex: the grid scrolls sideways, and this lets the arrow keys do it
        <div ref={wrap} class="grid-wrap" tabIndex={0} role="region" aria-label="Habit grid">
          <table class="grid">
            <thead>
              <tr>
                <th />
                {days.map((d) => (
                  <th key={d} scope="col" class={d === now ? 'now' : ''}>
                    {+d.slice(8)}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {habits.map((h) => (
                <tr key={h.id}>
                  <th scope="row">
                    <button type="button" class="link" onClick={() => setEditing(h)}>
                      {h.name}
                    </button>
                  </th>
                  {days.map((d) => {
                    const on = journal.ticked(h.id, d)
                    return (
                      <td key={d}>
                        <button
                          type="button"
                          disabled={d > now}
                          aria-pressed={on}
                          aria-label={`${h.name}, ${dayLabel(d, now)}`}
                          onClick={() => journal.tick(h.id, d, !on)}
                        >
                          {on ? <Glyph name="done" /> : null}
                        </button>
                      </td>
                    )
                  })}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {!habits.length && <p class="empty">Track something you want to do often, like reading or a walk.</p>}
      <button type="button" class="add" onClick={() => setEditing('new')}>
        Add a habit
      </button>
      {editing && <HabitSheet habit={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />}
    </>
  )
}

function HabitSheet({ habit, onClose }: { habit: Habit | null; onClose: () => void }) {
  const [name, setName] = useState(habit?.name ?? '')
  const [goal, setGoal] = useState(habit?.goal ?? 7)
  return (
    <Sheet title="Habit" onClose={onClose}>
      <h2>{habit ? 'Change habit' : 'Add a habit'}</h2>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          if (!name.trim()) return
          if (habit) journal.changeHabit(habit.id, { name: name.trim(), goal })
          else journal.addHabit(name.trim(), goal)
          onClose()
        }}
      >
        <label class="field">
          Name
          <input
            value={name}
            onInput={(e) => setName(e.currentTarget.value)}
            maxLength={60}
            autocomplete="off"
            autofocus
          />
        </label>
        <p class="field-label">Days a week</p>
        <Choice
          label="Days a week"
          value={goal}
          options={[1, 2, 3, 4, 5, 6, 7].map((v) => ({ v, text: String(v) }))}
          onPick={setGoal}
        />
        <div class="ends">
          {habit && (
            <button
              type="button"
              class="danger"
              onClick={() => {
                say('Habit removed. Its past ticks are kept.', journal.changeHabit(habit.id, { archived: true }))
                onClose()
              }}
            >
              Remove
            </button>
          )}
          <button type="button" onClick={onClose}>
            Cancel
          </button>
          <button type="submit" class="primary">
            Save
          </button>
        </div>
      </form>
    </Sheet>
  )
}

export function FuturePage() {
  const now = today.value
  const [adding, setAdding] = useState<string | null>(null)
  const early = journal.waitingFor(monthOf(now))
  return (
    <section class="page wide-page">
      <header>
        <h1>Future log</h1>
      </header>
      {early.length > 0 && (
        <Link to="/migrate/month" class="nudge">
          <Glyph name="migrated" />
          <span>
            {early.length} waiting for {monthName(monthOf(now)).split(' ')[0]}
          </span>
          <strong>Bring in</strong>
        </Link>
      )}
      <div class="future">
        {journal.futurePage(now).map(({ month: m, lines, also }) => (
          <section key={m}>
            <h2>
              {monthName(m)}
              <button type="button" class="icon" aria-label={`Add to ${monthName(m)}`} onClick={() => setAdding(m)}>
                <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
                  <path d="M12 6v12M6 12h12" />
                </svg>
              </button>
            </h2>
            <Rows lines={lines} />
            {also.length > 0 && <Elsewhere items={also} />}
          </section>
        ))}
      </div>
      {adding && (
        <Sheet title={monthName(adding)} onClose={() => setAdding(null)}>
          <h2>{monthName(adding)}</h2>
          <Capture from={'f/' + adding} focus />
          <button type="button" class="wide" onClick={() => setAdding(null)}>
            Close
          </button>
        </Sheet>
      )}
    </section>
  )
}

export function CollectionsPage() {
  const [query, setQuery] = useState('')
  const now = today.value
  const found = journal.search(query)
  const list = journal.collections()
  const old = journal.collections(true)
  const open = (id: string) => {
    const n = journal.items().filter((i) => i.log === 'c/' + id && journal.isOpen(i)).length
    return n ? `${n} open` : ''
  }
  return (
    <section class="page">
      <header>
        <h1>Collections</h1>
      </header>
      <input
        type="search"
        value={query}
        onInput={(e) => setQuery(e.currentTarget.value)}
        placeholder="Search the whole journal"
        aria-label="Search"
      />
      {query.trim() ? (
        found.length ? (
          <ul class="rows">
            {found.map((i) => (
              <Row key={i.id} line={plainLine(i)} hint={pageName(i.log, now)} />
            ))}
          </ul>
        ) : (
          <p class="empty">Nothing with those words.</p>
        )
      ) : (
        <>
          <div class="list">
            {list.map((c) => (
              <Link key={c.id} to={'/c/' + c.id}>
                <span>{c.title}</span>
                <small>{open(c.id)}</small>
              </Link>
            ))}
          </div>
          {!list.length && (
            <p class="empty">A page for anything that isn't one day: a project, a trip, books to read.</p>
          )}
          <form
            class="inline"
            onSubmit={(e) => {
              e.preventDefault()
              const title = new FormData(e.currentTarget).get('title')!.toString().trim()
              if (title) go('/c/' + journal.addCollection(title))
            }}
          >
            <input
              name="title"
              placeholder="New collection"
              aria-label="New collection"
              maxLength={120}
              autocomplete="off"
            />
            <button type="submit">Add</button>
          </form>
          {old.length > 0 && (
            <>
              <h2>Put away</h2>
              <div class="list">
                {old.map((c) => (
                  <Link key={c.id} to={'/c/' + c.id}>
                    <span>{c.title}</span>
                  </Link>
                ))}
              </div>
            </>
          )}
        </>
      )}
    </section>
  )
}

export function CollectionPage({ id }: { id: string }) {
  const [editing, setEditing] = useState(false)
  const c = journal.collection(id)
  if (!c)
    return (
      <section class="page">
        <header>
          <h1>Not found</h1>
        </header>
        <p>
          <Link to="/collections">All collections</Link>
        </p>
      </section>
    )
  return (
    <section class="page">
      <header>
        <h1>{c.title}</h1>
        <button
          type="button"
          class="icon"
          aria-label="Edit"
          title="Edit"
          aria-haspopup="dialog"
          onClick={() => setEditing(true)}
        >
          <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
            <path d="M5 19l1-4L15.5 5.5l3 3L9 18zM13.5 7.5l3 3" />
          </svg>
        </button>
        {c.archived && <p class="quiet under">Put away</p>}
      </header>
      <Rows
        lines={journal.page('c/' + id)}
        empty="Nothing here yet. Tasks you move to a day stay listed here, and get an X when they're done."
      />
      {editing && (
        <Sheet title="Collection" onClose={() => setEditing(false)}>
          <h2>Edit collection</h2>
          <form
            onSubmit={(e) => {
              e.preventDefault()
              const title = new FormData(e.currentTarget).get('title')!.toString().trim()
              if (title) journal.changeCollection(id, { title })
              setEditing(false)
            }}
          >
            <label class="field">
              Name
              <input name="title" defaultValue={c.title} maxLength={120} autocomplete="off" />
            </label>
            <div class="ends">
              <button
                type="button"
                onClick={() => {
                  say(c.archived ? 'Brought back' : 'Put away', journal.changeCollection(id, { archived: !c.archived }))
                  setEditing(false)
                }}
              >
                {c.archived ? 'Bring back' : 'Put away'}
              </button>
              <button type="button" onClick={() => setEditing(false)}>
                Cancel
              </button>
              <button type="submit" class="primary">
                Save
              </button>
            </div>
          </form>
        </Sheet>
      )}
    </section>
  )
}

export function MigratePage({ month }: { month: boolean }) {
  const now = today.value
  const m = monthOf(now)
  const name = monthName(m).split(' ')[0]
  return (
    <section class="page">
      <header>
        <h1>{month ? `Set up ${name}` : 'Migrate'}</h1>
        <p class="quiet under">{month ? 'From the future log and earlier months' : 'Open tasks from earlier days'}</p>
      </header>
      {month ? (
        <Sorter
          key="m"
          find={() => [...journal.waitingFor(m), ...journal.leftInMonths(m)]}
          done={`${name} is set up.`}
        />
      ) : (
        <Sorter key="d" find={() => journal.leftOpen(now)} done="Earlier days are settled." />
      )}
      <p class="after">
        <Link to="/">Go to today</Link>
      </p>
    </section>
  )
}
export const dayFrom = (s: string) => (isDay(s) ? s : null)
