import { useState } from 'preact/hooks'
import {
  addDays,
  addMonths,
  longDay,
  monthName,
  monthOf,
  monthWeeks,
  weekdayName,
  weekStart,
  type Day,
  type Month,
} from './core/dates'
import { journal, today } from './state'
import { Sheet } from './ui'

/** The page's title, which zooms out when pressed. The name is what it says in full, with what stands on the line under it. */
export const ZoomTitle = ({ title, name, onZoom }: { title: string; name: string; onZoom: () => void }) => (
  <h1>
    <button type="button" class="zoom" aria-label={name} aria-haspopup="dialog" onClick={onZoom}>
      {title}
    </button>
  </h1>
)

export function Step({ label, onStep, off }: { label: string; onStep: () => void; off?: boolean }) {
  return (
    <button type="button" class="icon" aria-label={label} disabled={off} onClick={onStep}>
      <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
        <path d={label.startsWith('Previous') ? 'M14.5 6l-6 6l6 6' : 'M9.5 6l6 6l-6 6'} />
      </svg>
    </button>
  )
}

/** One place on a zoomed-out page: shaded when something is written there, solid when it is now, ringed when it is the page behind. */
function Cell({
  text,
  name,
  now,
  here,
  filled,
  onPick,
}: {
  text: string
  name: string
  now: boolean
  here: boolean
  filled: boolean
  onPick: () => void
}) {
  return (
    <button
      type="button"
      class={`cell ${filled ? 'filled' : ''} ${now ? 'now' : ''} ${here ? 'here' : ''}`}
      aria-current={now ? 'date' : undefined}
      aria-label={[name, now && 'now', here && 'open', filled ? 'has entries' : 'empty'].filter(Boolean).join(', ')}
      onClick={onPick}
    >
      {text}
    </button>
  )
}

/** The journal from further away: a month of days and, one step further out, a year of months. */
export function Picker({
  day,
  month,
  onDay,
  onMonth,
  onClose,
}: {
  day?: Day
  month: Month
  onDay?: (d: Day) => void
  onMonth?: (m: Month) => void
  onClose: () => void
}) {
  const [at, setAt] = useState(month)
  const [far, setFar] = useState(!onDay)
  const now = today.value
  const { days, months } = journal.filled()
  const year = at.slice(0, 4)
  const from = weekStart(now, journal.firstWeekday)
  const title = far ? year : monthName(at)
  return (
    <Sheet title={onDay ? 'Pick a day' : 'Pick a month'} onClose={onClose}>
      <div class="picker-head">
        <h2 aria-live="polite">
          {far ? (
            title
          ) : (
            <button type="button" class="zoom" aria-label={`${title}, show the year`} onClick={() => setFar(true)}>
              {title}
            </button>
          )}
        </h2>
        <span class="turn">
          <Step label={far ? 'Previous year' : 'Previous month'} onStep={() => setAt(addMonths(at, far ? -12 : -1))} />
          <Step label={far ? 'Next year' : 'Next month'} onStep={() => setAt(addMonths(at, far ? 12 : 1))} />
        </span>
      </div>
      {far ? (
        <div class="cells year">
          {Array.from({ length: 12 }, (_, i) => `${year}-${String(i + 1).padStart(2, '0')}`).map((m) => (
            <Cell
              key={m}
              text={monthName(m).slice(0, 3)}
              name={monthName(m)}
              now={m === monthOf(now)}
              here={m === month}
              filled={months.has(m)}
              onPick={() => {
                if (onDay) {
                  setAt(m)
                  setFar(false)
                } else onMonth!(m)
              }}
            />
          ))}
        </div>
      ) : (
        <div class="cells">
          {Array.from({ length: 7 }, (_, i) => (
            <span key={i} class="weekday" aria-hidden="true">
              {weekdayName(addDays(from, i))[0]}
            </span>
          ))}
          {monthWeeks(at, journal.firstWeekday)
            .flat()
            .map((d, i) =>
              d ? (
                <Cell
                  key={d}
                  text={String(+d.slice(8))}
                  name={longDay(d)}
                  now={d === now}
                  here={d === day}
                  filled={days.has(d)}
                  onPick={() => onDay!(d)}
                />
              ) : (
                <span key={i} />
              ),
            )}
        </div>
      )}
      <p class="quiet key">
        <i class="cell filled" />
        Has entries
        <i class="cell now" />
        {far ? 'This month' : 'Today'}
      </p>
      <div class="ends">
        <button type="button" onClick={() => (onDay ? onDay(now) : onMonth!(monthOf(now)))}>
          {onDay ? 'Go to today' : 'Go to this month'}
        </button>
        <button type="button" onClick={onClose}>
          Close
        </button>
      </div>
    </Sheet>
  )
}
