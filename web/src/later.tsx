import { addDays, addMonths, type Day, dayLabel, isDay, monthName, monthOf, weekStart } from './core/dates'
import { journal, today } from './state'
import { Glyph, Sheet } from './ui'

/** Picks a day, a month or someday. */
export function LaterSheet({
  title,
  onPick,
  onClose,
  today: withToday,
}: {
  title: string
  onPick: (p: { date?: Day; month?: string }) => void
  onClose: () => void
  today?: boolean
}) {
  const now = today.value
  const monday = addDays(weekStart(now, 1), 7)
  const days = [
    ...(withToday ? [now] : []),
    addDays(now, 1),
    addDays(now, 2),
    ...(monday > addDays(now, 2) ? [monday] : []),
  ]
  return (
    <Sheet title={title} onClose={onClose}>
      <h2>{title}</h2>
      <div class="chips">
        {days.map((d) => (
          <button key={d} type="button" onClick={() => onPick({ date: d })}>
            {dayLabel(d, now)}
          </button>
        ))}
      </div>
      <label class="field">
        Pick a day
        <input
          type="date"
          min={now}
          onChange={(e) => {
            const d = e.currentTarget.value
            if (isDay(d)) onPick({ date: d })
          }}
        />
      </label>
      <h3>Or a month in the future log</h3>
      <div class="chips months">
        {Array.from({ length: 12 }, (_, i) => addMonths(monthOf(now), i + 1)).map((m) => (
          <button key={m} type="button" onClick={() => onPick({ month: m })}>
            {monthName(m)}
          </button>
        ))}
        <button type="button" onClick={() => onPick({ month: 'someday' })}>
          Someday
        </button>
      </div>
      <button type="button" class="wide" onClick={onClose}>
        Cancel
      </button>
    </Sheet>
  )
}

export function CollectionSheet({ onPick, onClose }: { onPick: (id: string) => void; onClose: () => void }) {
  return (
    <Sheet title="Move to a collection" onClose={onClose}>
      <h2>Move to a collection</h2>
      <div class="list">
        {journal.collections().map((c) => (
          <button key={c.id} type="button" onClick={() => onPick(c.id)}>
            <Glyph name="migrated" />
            {c.title}
          </button>
        ))}
      </div>
      <NewCollection onAdd={onPick} />
      <button type="button" class="wide" onClick={onClose}>
        Cancel
      </button>
    </Sheet>
  )
}

export const NewCollection = ({ onAdd }: { onAdd: (id: string) => void }) => (
  <form
    class="inline"
    onSubmit={(e) => {
      e.preventDefault()
      const title = new FormData(e.currentTarget).get('title')!.toString().trim()
      if (title) onAdd(journal.addCollection(title))
    }}
  >
    <input name="title" placeholder="New collection" aria-label="New collection" maxLength={120} autocomplete="off" />
    <button type="submit">Add</button>
  </form>
)
