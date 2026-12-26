import type { ComponentChildren } from 'preact'
import { useLayoutEffect, useRef } from 'preact/hooks'
import { type GlyphName, glyphs, type IconName, icons } from './glyphs'
import { go } from './state'

export function Glyph({ name, draw }: { name: GlyphName; draw?: boolean }) {
  const g = glyphs[name]
  return (
    <svg class={'glyph' + (draw ? ' draw' : '')} viewBox="0 0 24 24" aria-hidden="true">
      {'fill' in g ? <path d={g.fill} class="f" /> : <path d={g.stroke} pathLength={1} />}
    </svg>
  )
}

export const Icon = ({ name }: { name: IconName }) => (
  <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
    <path d={icons[name]} />
  </svg>
)

export function Link({
  to,
  children,
  ...rest
}: {
  to: string
  children: ComponentChildren
  class?: string
  'aria-label'?: string
  'aria-current'?: 'page'
}) {
  return (
    <a
      href={to}
      {...rest}
      onClick={(e) => {
        if (e.metaKey || e.ctrlKey || e.shiftKey || e.button) return
        e.preventDefault()
        go(to)
      }}
    >
      {children}
    </a>
  )
}

/** A dialog that closes on Escape, on Back and on a press outside. */
export function Sheet({
  title,
  onClose,
  children,
}: {
  title: string
  onClose: () => void
  children: ComponentChildren
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const close = useRef(onClose)
  close.current = onClose
  // Before the page is painted, so that Escape always has a sheet to close.
  useLayoutEffect(() => {
    const d = ref.current!
    const before = document.activeElement as HTMLElement | null
    d.showModal?.()
    return () => {
      d.close?.()
      before?.focus?.()
    }
  }, [])
  return (
    <dialog
      ref={ref}
      class="sheet"
      aria-label={title}
      autofocus
      onCancel={(e) => {
        e.preventDefault()
        close.current()
      }}
      onPointerDown={(e) => {
        if (e.target === ref.current) close.current()
      }}
    >
      <div class="sheet-body">{children}</div>
    </dialog>
  )
}

export function Choice<T extends string | number>({
  label,
  value,
  options,
  onPick,
}: {
  label: string
  value: T
  options: { v: T; text: string; glyph?: GlyphName }[]
  onPick: (v: T) => void
}) {
  return (
    <div class="choice" role="group" aria-label={label}>
      {options.map((o) => (
        <button key={o.v} type="button" aria-pressed={o.v === value} onClick={() => onPick(o.v)}>
          {o.glyph && <Glyph name={o.glyph} />}
          {o.text}
        </button>
      ))}
    </div>
  )
}
/** Keeps the keyboard up on phones when a button beside a text field is pressed. */
export const keepFocus = {
  onPointerDown: (e: Event) => e.preventDefault(),
  onMouseDown: (e: Event) => e.preventDefault(),
}

export const typing = () => {
  const a = document.activeElement
  return !!a && (a.matches('input, textarea, select') || !!a.closest('dialog'))
}
