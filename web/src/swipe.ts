import { useRef } from 'preact/hooks'

const EDGE = 24 // where a swipe belongs to the browser, which goes back
const pageIn = (e: PointerEvent) => (e.currentTarget as HTMLElement).querySelector<HTMLElement>('.turns')!
const still = () => matchMedia('(prefers-reduced-motion: reduce)').matches

/**
 * Lets a finger pull the page aside to turn it: left for the next one (1), right for the one before (-1). Up and down still scroll.
 * The handlers go on what holds the page (.turns), because the page is not under the next finger while it moves.
 */
export function useSwipe(onTurn: (by: 1 | -1) => void) {
  const start = useRef<{ x: number; y: number; at: number; pulling: boolean } | null>(null)
  const turning = useRef<(() => void) | null>(null) // ends a turn that is still under way
  const pull = (e: PointerEvent) => e.clientX - start.current!.x
  const letGo = async (page: HTMLElement, by: number) => {
    const from = page.style.transform
    page.style.transform = ''
    if (still()) {
      if (by) onTurn(by > 0 ? 1 : -1)
      return
    }
    if (!by) {
      page.animate([{ transform: from }, { transform: 'none' }], { duration: 160, easing: 'ease-out' })
      return
    }
    const out = page.animate([{ transform: from }, { transform: `translateX(${-100 * by}%)` }], {
      duration: 120,
      easing: 'ease-in',
      fill: 'forwards',
    })
    const turn = () => {
      turning.current = null
      out.cancel()
      if (page.isConnected) onTurn(by > 0 ? 1 : -1) // or else another page was opened meanwhile
    }
    turning.current = turn
    try {
      await out.finished
    } catch {
      return
    }
    if (turning.current !== turn) return
    turn()
    page.animate(
      [
        { transform: `translateX(${40 * by}%)`, opacity: 0 },
        { transform: 'none', opacity: 1 },
      ],
      { duration: 160, easing: 'ease-out' },
    )
  }
  return {
    onPointerDown: (e: PointerEvent) => {
      if (!e.isPrimary) return
      const page = pageIn(e)
      const onPage = page.contains(e.target as Node) || page.getAnimations().length > 0
      turning.current?.() // the next swipe starts from the next page
      start.current =
        e.pointerType === 'touch' && onPage && e.clientX > EDGE && e.clientX < innerWidth - EDGE
          ? { x: e.clientX, y: e.clientY, at: e.timeStamp, pulling: false }
          : null
    },
    onPointerMove: (e: PointerEvent) => {
      const s = start.current
      if (!s || !e.isPrimary) return
      if (Math.abs(pull(e)) > 10 && Math.abs(pull(e)) > Math.abs(e.clientY - s.y)) {
        if (!s.pulling) for (const a of pageIn(e).getAnimations()) a.cancel()
        s.pulling = true
      }
      if (s.pulling) pageIn(e).style.transform = `translateX(${pull(e)}px)`
    },
    onPointerUp: (e: PointerEvent) => {
      const s = start.current
      if (!s || !e.isPrimary) return
      const page = pageIn(e)
      const [x, speed] = [pull(e), Math.abs(pull(e)) / (e.timeStamp - s.at)] // pixels, and pixels in a millisecond
      start.current = null
      if (s.pulling)
        void letGo(page, Math.abs(x) > page.offsetWidth / 4 || (Math.abs(x) > 40 && speed > 0.4) ? -Math.sign(x) : 0)
    },
    onPointerCancel: (e: PointerEvent) => {
      if (start.current?.pulling) void letGo(pageIn(e), 0)
      start.current = null
    },
  }
}
