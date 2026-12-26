import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks'
import { type Captured, type Kind, place } from './core/capture'
import { type Day, dayLabel, monthName } from './core/dates'
import { LaterSheet } from './later'
import { clock, journal, say, today } from './state'
import { Glyph, keepFocus, typing } from './ui'

export const KINDS: { kind: Kind; name: string }[] = [
  { kind: 'task', name: 'Task' },
  { kind: 'event', name: 'Event' },
  { kind: 'note', name: 'Note' },
]

export function pageName(log: string, now: Day): string {
  const rest = log.slice(2)
  if (log[0] === 'd') return dayLabel(rest, now)
  if (log[0] === 'm') return monthName(rest) + ' tasks'
  if (log[0] === 'f') return rest === 'someday' ? 'Someday' : `Future log, ${monthName(rest)}`
  return journal.collection(rest)?.title ?? 'a collection'
}

type Picked = Pick<Captured, 'date' | 'month'>

/**
 * Type, then press one of three pens. Dates are read from the text and shown before anything is saved.
 * away: from is not the page on screen, so say where the bullet goes.
 */
export function Capture({
  from,
  start = '',
  onDone,
  focus,
  inline,
  away,
}: {
  from: string
  start?: string
  onDone?: () => void
  focus?: boolean
  inline?: boolean
  away?: boolean
}) {
  const [text, setText] = useState(start)
  const [plain, setPlain] = useState(false) // the date in the text is only text
  const [picked, setPicked] = useState<Picked | null>(null)
  const [keep, setKeep] = useState<boolean | undefined>()
  const [star, setStar] = useState(false)
  const [idea, setIdea] = useState(false)
  const [picking, setPicking] = useState(false)
  const input = useRef<HTMLTextAreaElement>(null)
  const now = today.value

  useEffect(() => {
    setKeep(undefined) // a choice about the page before
    if (focus) input.current?.focus({ preventScroll: true })
  }, [from, focus])
  useLayoutEffect(() => {
    // as tall as the words, up to the three lines that the style allows
    const box = input.current!
    box.style.height = ''
    if (text) box.style.height = box.scrollHeight + box.offsetHeight - box.clientHeight + 'px' // the border is room that a fourth line can't peek into
  }, [text])
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'n' || e.metaKey || e.ctrlKey || e.altKey || typing()) return
      e.preventDefault()
      input.current?.focus()
    }
    addEventListener('keydown', key)
    return () => removeEventListener('keydown', key)
  }, [])

  const read = journal.read(text, now, !plain && !picked)
  const c: Captured = { ...read, ...picked }
  const suggested = c.kind ?? 'task'
  const at = place(c, from, now, keep)
  const dated = !!(c.date || c.month || c.time)
  const canKeep =
    /^[dc]/.test(from) && dated && (at.log !== from || keep !== undefined || !!at.by) && !(c.date && c.date <= now)

  const reset = () => {
    setText('')
    setPlain(false)
    setPicked(null)
    setKeep(undefined)
    setStar(false)
    setIdea(false)
  }
  const log = (kind: Kind) => {
    if (!c.text) {
      input.current?.focus()
      return
    }
    const { undo, at } = journal.add(c, kind, from, now, { keep, star, idea })
    if (at.log !== from || away)
      say(`${KINDS.find((k) => k.kind === kind)!.name} put on ${pageName(dated ? at.log : from, now)}`, undo)
    reset()
    input.current?.focus()
    onDone?.()
  }

  const when = [
    c.date && (c.by ? 'Due ' : '') + dayLabel(c.date, now),
    c.month && monthName(c.month),
    c.time && (c.by && !c.date ? 'by ' : '') + clock(c.time),
  ]
    .filter(Boolean)
    .join(', ')
  return (
    <form
      class={`capture ${inline ? 'inline-capture' : ''} ${text || picked || star || idea ? 'begun' : ''}`}
      onSubmit={(e) => {
        e.preventDefault()
        log(suggested)
      }}
    >
      {!dated && away && c.text && (
        <div class="reading" aria-live="polite">
          <span class="quiet">Goes to {pageName(from, now)}</span>
        </div>
      )}
      {dated && text && (
        <div class="reading" aria-live="polite">
          <span>
            <strong>{when}</strong>
          </span>
          {canKeep ? (
            <button type="button" class="link" {...keepFocus} onClick={() => setKeep(at.log !== from)}>
              {at.log !== from ? `Goes to ${pageName(at.log, now)}` : `Stays on ${pageName(from, now)}`}
              <span class="hint"> · change</span>
            </button>
          ) : (
            (at.log !== from || away) && <span class="quiet">Goes to {pageName(at.log, now)}</span>
          )}
          <button
            type="button"
            class="icon"
            {...keepFocus}
            aria-label="Not a date"
            onClick={() => {
              setPicked(null)
              setPlain(true)
              setKeep(undefined)
            }}
          >
            ×
          </button>
        </div>
      )}
      <div class="capture-box">
        <div class="capture-line">
          <textarea
            ref={input}
            rows={1}
            value={text}
            placeholder={`Log to ${pageName(from, now)}`}
            aria-label="New bullet"
            autocomplete="off"
            enterkeyhint="done"
            maxLength={2000}
            onInput={(e) => {
              setText(e.currentTarget.value.replace(/[\r\n]+/g, ' '))
              if (!e.currentTarget.value) {
                setPlain(false)
                setKeep(undefined)
              }
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.isComposing) {
                e.preventDefault()
                log(suggested)
              }
              if (e.key === 'Escape') {
                reset()
                e.currentTarget.blur()
              }
              const i = ['1', '2', '3'].indexOf(e.key)
              if (i >= 0 && (e.ctrlKey || e.altKey)) {
                e.preventDefault()
                log(KINDS[i].kind)
              }
            }}
          />
          <button
            type="button"
            class="icon"
            {...keepFocus}
            aria-pressed={star}
            aria-label="Star"
            title="Star"
            onClick={() => setStar(!star)}
          >
            <Glyph name="star" />
          </button>
          <button
            type="button"
            class="icon"
            {...keepFocus}
            aria-pressed={idea}
            aria-label="Idea"
            title="Idea"
            onClick={() => setIdea(!idea)}
          >
            <Glyph name="idea" />
          </button>
          <button
            type="button"
            class="icon"
            aria-label="Pick a date"
            title="Pick a date"
            onClick={() => setPicking(true)}
          >
            <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
              <path d="M5 7h14v12H5zM5 11h14M9 4.5V8M15 4.5V8" />
            </svg>
          </button>
        </div>
        <div class="pens">
          {KINDS.map(({ kind, name }, i) => (
            <button
              key={kind}
              type="button"
              {...keepFocus}
              class={kind === suggested && c.text ? 'pen on' : 'pen'}
              title={`Log as ${name.toLowerCase()} (Ctrl+${i + 1})`}
              onClick={() => log(kind)}
            >
              <Glyph name={kind} />
              {name}
            </button>
          ))}
        </div>
      </div>
      {picking && (
        <LaterSheet
          title="When?"
          today
          onClose={() => setPicking(false)}
          onPick={(p) => {
            setPicked(p)
            setPicking(false)
            setKeep(undefined)
            input.current?.focus()
          }}
        />
      )}
    </form>
  )
}
