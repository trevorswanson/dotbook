import { useRef } from 'preact/hooks'

const EDGE = 24 // where a swipe belongs to the browser, which goes back
const still = () => matchMedia('(prefers-reduced-motion: reduce)').matches

/** Lets a finger pull the page aside to turn it: left for the next one (1), right for the one before (-1). Up and down still scroll. */
export function useSwipe(onTurn: (by: 1 | -1) => void) {
  const start = useRef<{ x: number; y: number; at: number; pulling: boolean } | null>(null)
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
    try {
      await page.animate([{ transform: from }, { transform: `translateX(${-100 * by}%)` }], {
        duration: 120,
        easing: 'ease-in',
        fill: 'forwards',
      }).finished
    } catch {
      return
    }
    if (!page.isConnected) return // another page was opened meanwhile
    onTurn(by > 0 ? 1 : -1)
    for (const a of page.getAnimations()) a.cancel()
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
      start.current =
        e.pointerType === 'touch' && e.isPrimary && e.clientX > EDGE && e.clientX < innerWidth - EDGE
          ? { x: e.clientX, y: e.clientY, at: e.timeStamp, pulling: false }
          : null
    },
    onPointerMove: (e: PointerEvent) => {
      const s = start.current
      if (!s || !e.isPrimary) return
      if (Math.abs(pull(e)) > 10 && Math.abs(pull(e)) > Math.abs(e.clientY - s.y)) s.pulling = true
      if (s.pulling) (e.currentTarget as HTMLElement).style.transform = `translateX(${pull(e)}px)`
    },
    onPointerUp: (e: PointerEvent) => {
      const s = start.current
      if (!s || !e.isPrimary) return
      const page = e.currentTarget as HTMLElement
      const [x, speed] = [pull(e), Math.abs(pull(e)) / (e.timeStamp - s.at)] // pixels, and pixels in a millisecond
      start.current = null
      if (s.pulling)
        void letGo(page, Math.abs(x) > page.offsetWidth / 4 || (Math.abs(x) > 40 && speed > 0.4) ? -Math.sign(x) : 0)
    },
    onPointerCancel: (e: PointerEvent) => {
      if (start.current?.pulling) void letGo(e.currentTarget as HTMLElement, 0)
      start.current = null
    },
  }
}
