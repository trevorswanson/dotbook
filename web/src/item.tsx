import { useRef, useState } from 'preact/hooks'
import { KINDS, pageName } from './capture'
import { addDays, type Day, dayLabel, monthOf } from './core/dates'
import type { Item, Line, Undo, When } from './core/journal'
import type { GlyphName } from './glyphs'
import { CollectionSheet, LaterSheet } from './later'
import { clock, journal, opened, say, today } from './state'
import { Choice, Glyph, Sheet } from './ui'

export function whenLabel(i: Item, now: Day): string {
  const parts = [i.date && dayLabel(i.date, now), i.time && clock(i.time)].filter(Boolean).join(', ')
  return parts && i.by ? 'Due ' + parts : parts
}

export function toggleDone(i: Item) {
  const undo = journal.setDone(i.id, !i.done)
  if (!i.done) say('Done', undo)
}

function sign(line: Line): GlyphName {
  if (line.sign && !(line.item.done && line.item.kind === 'task')) return line.sign
  return line.item.done && line.item.kind === 'task' ? 'done' : line.item.kind
}

export function Row({ line, nested, hint }: { line: Line; nested?: boolean; hint?: string }) {
  const { item: i } = line
  const now = today.value
  const [fresh, setFresh] = useState(false)
  const name = sign(line)
  const gone = !!line.sign
  const clash = !gone && journal.conflicts(i.id).length > 0
  const here = 'd/' + i.date === i.log && !i.by && !line.loose // the page already says which day
  const shown = here ? i.time && clock(i.time) : whenLabel(i, now)
  const late = !!i.by && !!i.date && i.date < now && journal.isOpen(i)
  const toggles = i.kind === 'task' && !i.dropped && (!gone || !!i.done)
  return (
    <li>
      <div
        class={`row ${i.done && i.kind === 'task' ? 'done' : ''} ${i.dropped ? 'dropped' : ''} ${gone ? 'gone' : ''} ${nested ? 'nested' : ''}`}
      >
        <span class="margin">
          {i.star && (
            <span title="Star" class="star">
              <Glyph name="star" />
            </span>
          )}
          {i.idea && (
            <span title="Idea" class="idea">
              <Glyph name="idea" />
            </span>
          )}
        </span>
        {toggles ? (
          <button
            type="button"
            class="bullet"
            aria-pressed={!!i.done}
            aria-label={`Done: ${i.text}`}
            onClick={() => {
              setFresh(true)
              toggleDone(i)
            }}
          >
            <Glyph key={name} name={name} draw={fresh} />
          </button>
        ) : (
          <span class="bullet" title={line.sign ? `Moved to ${pageName(i.log, now)}` : undefined}>
            <Glyph name={name} />
          </span>
        )}
        <button
          type="button"
          class="words"
          onClick={() => {
            opened.value = i.id
          }}
        >
          <span class="text">{i.text || 'Empty'}</span>
          {(shown || gone || hint || clash || i.body) && (
            <span class="meta">
              {shown && <span class={late ? 'late' : ''}>{shown}</span>}
              {gone && <span>{pageName(i.log, now)}</span>}
              {hint && <span>{hint}</span>}
              {i.body && !gone && <span>Has details</span>}
              {clash && <span class="late">Two versions</span>}
            </span>
          )}
        </button>
      </div>
      {line.children.length > 0 && (
        <ul>
          {line.children.map((c) => (
            <Row key={c.item.id + c.sign} line={c} nested />
          ))}
        </ul>
      )}
    </li>
  )
}

export const plainLine = (item: Item): Line => ({ item, order: 0, sign: null, children: [], loose: true })

export function Rows({ lines, empty }: { lines: Line[]; empty?: string }) {
  if (!lines.length) return empty ? <p class="empty">{empty}</p> : null
  return (
    <ul class="rows">
      {lines.map((l) => (
        <Row key={l.item.id + l.sign} line={l} />
      ))}
    </ul>
  )
}

const WORDS: Record<string, string> = { text: 'wording', body: 'details' }

export function ItemSheet() {
  const id = opened.value
  const i = id ? journal.item(id) : null
  if (!i) return null
  return <Editor key={i.id} i={i} />
}

/** Makes a change and says what it did, with a way to undo it. */
export type Act = (what: string, run: () => Undo) => void

export function ScheduleSheet({ id, act, onClose }: { id: string; act: Act; onClose: () => void }) {
  const now = today.value
  return (
    <LaterSheet
      title="Schedule"
      onClose={onClose}
      onPick={({ date, month }) =>
        act(`Moved to ${pageName(date ? 'd/' + date : 'f/' + month, now)}`, () =>
          date ? journal.schedule(id, date, now) : journal.scheduleMonth(id, month!, now),
        )
      }
    />
  )
}

function Editor({ i }: { i: Item }) {
  const now = today.value
  const [asking, setAsking] = useState<'later' | 'collection' | null>(null)
  const text = useRef<HTMLTextAreaElement>(null)
  const body = useRef<HTMLTextAreaElement>(null)
  const [when, setWhen] = useState<When>({ date: i.date, time: i.time, by: i.by })
  const [start] = useState(when)
  const dated = when.date !== start.date || when.time !== start.time || !!when.by !== !!start.by // by hand, not from another device
  const goesTo = dated ? journal.pageWhen(i, when, now) : i.log
  /** A date is saved on closing, not at every key: typing a year passes through the year 2. */
  const saveWhen = (tell: boolean) => {
    if (!dated) return
    const undo = journal.setWhen(i.id, when, now)
    if (tell && goesTo !== i.log) say(`Moved to ${pageName(goesTo, now)}`, undo)
  }
  const save = (tell = false) => {
    const t = text.current?.value.replace(/\s+/g, ' ').trim()
    const b = body.current?.value.trim()
    const f: { text?: string; body?: string } = {}
    if (t && t !== i.text) f.text = t
    if (b !== undefined && b !== i.body) f.body = b
    if (Object.keys(f).length) journal.change(i.id, f)
    saveWhen(tell)
  }
  const close = () => {
    save(true)
    opened.value = null
  }
  const act: Act = (what, run) => {
    save()
    const undo = run()
    opened.value = null
    say(what, undo)
  }
  const moveTo = (log: string) => act(`Moved to ${pageName(log, now)}`, () => journal.move(i.id, log, now))
  const month = 'm/' + monthOf(now)
  const page = journal.page(i.log)
  const canNest = page.findIndex((l) => l.item.id === i.id) > 0
  const conflicts = journal.conflicts(i.id)
  return (
    <Sheet title="Bullet" onClose={close}>
      <textarea
        ref={text}
        class="edit-text"
        defaultValue={i.text}
        rows={2}
        aria-label="Text"
        maxLength={2000}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            e.preventDefault()
            close()
          }
        }}
      />
      {conflicts.map((c) => (
        <div class="clash" key={c.id}>
          <p>This {WORDS[c.field] ?? c.field} was changed on two devices. The other version:</p>
          <blockquote>{c.value}</blockquote>
          <div class="chips">
            <button
              type="button"
              onClick={() => {
                const undo = journal.settle(c, false)
                say('Kept this version', undo)
              }}
            >
              Keep this one
            </button>
            <button
              type="button"
              onClick={() => {
                journal.settle(c, true)
                if (text.current && c.field === 'text') text.current.value = c.value
                if (body.current && c.field === 'body') body.current.value = c.value
                say('Switched to the other version')
              }}
            >
              Use the other
            </button>
          </div>
        </div>
      ))}
      <Choice
        label="Kind"
        value={i.kind}
        options={KINDS.map((k) => ({ v: k.kind, text: k.name, glyph: k.kind }))}
        onPick={(kind) => {
          journal.setKind(i.id, kind, now)
          if (kind !== 'task') setWhen({ ...when, by: false })
        }}
      />
      <div class="chips">
        <button type="button" aria-pressed={i.star} onClick={() => journal.change(i.id, { star: !i.star })}>
          <Glyph name="star" />
          Star
        </button>
        <button type="button" aria-pressed={i.idea} onClick={() => journal.change(i.id, { idea: !i.idea })}>
          <Glyph name="idea" />
          Idea
        </button>
        {i.kind === 'task' && !i.dropped && (
          <button type="button" aria-pressed={!!i.done} onClick={() => journal.setDone(i.id, !i.done)}>
            <Glyph name="done" />
            Done
          </button>
        )}
      </div>

      <h3>Move from {pageName(i.log, now)}</h3>
      <div class="chips">
        {i.log !== 'd/' + now && (
          <button type="button" onClick={() => moveTo('d/' + now)}>
            Today
          </button>
        )}
        {i.log !== 'd/' + addDays(now, 1) && (
          <button
            type="button"
            onClick={() => act('Moved to tomorrow', () => journal.move(i.id, 'd/' + addDays(now, 1), now))}
          >
            Tomorrow
          </button>
        )}
        {i.log !== month && (
          <button type="button" onClick={() => moveTo(month)}>
            This month
          </button>
        )}
        <button
          type="button"
          onClick={() => {
            save()
            setAsking('later')
          }}
        >
          Schedule…
        </button>
        <button
          type="button"
          onClick={() => {
            save()
            setAsking('collection')
          }}
        >
          Collection…
        </button>
      </div>

      <h3>Date</h3>
      <div class="inline">
        <input
          type="date"
          aria-label="Date"
          min="1900-01-01"
          max="2199-12-31"
          defaultValue={i.date ?? ''}
          onInput={(e) => {
            if (e.currentTarget.validity.valid) {
              const date = e.currentTarget.value || null
              setWhen(date ? { ...when, date } : { date, time: null })
            }
          }}
        />
        <input
          type="time"
          aria-label="Time"
          value={when.time ?? ''}
          onInput={(e) => {
            if (e.currentTarget.validity.valid) setWhen({ ...when, time: e.currentTarget.value || null })
          }}
        />
        {when.date && i.kind === 'task' && (
          <label class="check">
            <input
              type="checkbox"
              checked={!!when.by}
              onChange={(e) => setWhen({ ...when, by: e.currentTarget.checked })}
            />
            Deadline
          </label>
        )}
      </div>
      {goesTo !== i.log && (
        <p class="quiet" aria-live="polite">
          Moves to {pageName(goesTo, now)} when you close this
        </p>
      )}

      <h3>Details</h3>
      <textarea
        ref={body}
        defaultValue={i.body}
        rows={3}
        aria-label="Details"
        placeholder="Anything longer than a line"
      />

      <h3>On the page</h3>
      <div class="chips">
        <button type="button" onClick={() => journal.shift(i.id, -1)}>
          Move up
        </button>
        <button type="button" onClick={() => journal.shift(i.id, 1)}>
          Move down
        </button>
        {i.parent ? (
          <button type="button" onClick={() => journal.nest(i.id, false)}>
            Take out
          </button>
        ) : (
          canNest && (
            <button type="button" onClick={() => journal.nest(i.id, true)}>
              Nest under the one above
            </button>
          )
        )}
      </div>
      <div class="ends">
        {i.dropped ? (
          <button type="button" onClick={() => act('Picked up again', () => journal.setDropped(i.id, false))}>
            Pick up again
          </button>
        ) : (
          <button type="button" onClick={() => act('Dropped', () => journal.setDropped(i.id, true))}>
            Drop
          </button>
        )}
        <button type="button" class="danger" onClick={() => act('Deleted', () => journal.remove(i.id))}>
          Delete
        </button>
        <button type="button" class="primary" onClick={close}>
          Close
        </button>
      </div>
      {asking === 'later' && <ScheduleSheet id={i.id} act={act} onClose={() => setAsking(null)} />}
      {asking === 'collection' && <CollectionSheet onClose={() => setAsking(null)} onPick={(c) => moveTo('c/' + c)} />}
    </Sheet>
  )
}
