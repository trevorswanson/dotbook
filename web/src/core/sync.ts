// Keeps the local copy and the server in step. Everything it does can be repeated safely.
import type { Meta, Pending, Rec, Store } from './store'

export type SyncState = 'synced' | 'syncing' | 'offline' | 'signin' | 'refused' | 'full' | 'locked' | 'opened'
export class SignInNeeded extends Error {}
export class ClockRefused extends Error {
  constructor(public now: number) {
    super('clock')
  }
}
export class Refused extends Error {}

export interface SyncReply {
  epoch: string
  now: number
  /** When that was, on performance.now(). Unset if the request took too long to tell. */
  at?: number
  cursor: number
  more: boolean
  reset: boolean
  /** The server has checked that this device has the key that the journal has now. */
  proven?: boolean
  records: Rec[]
}
export interface Link {
  sync(
    body: { protocol: number; epoch: string; cursor: number; changes: Pending[]; sealed?: boolean; proof?: string },
    signal: AbortSignal,
  ): Promise<SyncReply>
  wait(meta: Meta, signal: AbortSignal): Promise<number>
}

/** locked: the journal is encrypted, and this device has no key. opened: this device has one, but the journal isn't encrypted. */
const REFUSALS: Record<string, SyncState> = { full: 'full', sealed: 'locked', not_sealed: 'opened' }

const PROTOCOL = 1
const BATCH = 500

/** One full exchange: push everything, then pull until there is nothing left. */
export async function exchange(store: Store, link: Link, signal: AbortSignal, wall: () => number = Date.now) {
  let restamped = 0
  for (;;) {
    const changes = store.outgoing(BATCH)
    let reply: SyncReply
    try {
      reply = await link.sync({ protocol: PROTOCOL, ...store.meta, changes }, signal)
    } catch (e) {
      if (!(e instanceof ClockRefused) || restamped++ > 2) throw e
      store.restamp(e.now)
      continue
    }
    if (reply.reset) {
      store.startOver(reply.epoch)
      continue
    }
    // Only the request counts. Encrypting takes time too, and mostly after it, which would make this device's changes look old.
    if (reply.at !== undefined) store.clock.offset = Math.round(reply.now - (wall() - (performance.now() - reply.at)))
    store.receive(reply.records, changes, { epoch: reply.epoch, cursor: reply.cursor })
    if (!reply.more && !store.pending.size) return
  }
}

export class Syncer {
  state: SyncState = 'syncing'
  private running = false
  private again = false
  private stopped = true
  private fails = 0
  private timer: ReturnType<typeof setTimeout> | undefined
  private abort = new AbortController()
  private off = () => {}

  constructor(
    private store: Store,
    private link: Link,
    private changed: (s: SyncState) => void,
    /** This device and the server have the same journal now. */
    private met: () => void = () => {},
  ) {}

  start() {
    if (!this.stopped) return
    this.stopped = false
    this.abort = new AbortController()
    this.off = this.store.subscribe((mine) => {
      if (mine) this.soon(250)
    })
    void this.run()
    void this.listen()
  }
  stop() {
    this.stopped = true
    this.off()
    clearTimeout(this.timer)
    this.abort.abort()
  }
  /** Try now, for example when the network or the window comes back. */
  nudge() {
    this.fails = 0
    this.soon(0)
  }

  private soon(ms: number) {
    if (this.stopped) return
    clearTimeout(this.timer)
    this.timer = setTimeout(() => void this.run(), ms)
  }
  private set(s: SyncState) {
    if (s !== this.state) {
      this.state = s
      this.changed(s)
    }
  }

  private async run() {
    if (this.running) {
      this.again = true
      return
    }
    this.running = true
    const { signal } = this.abort
    try {
      if (this.store.pending.size) this.set('syncing')
      await exchange(this.store, this.link, signal)
      this.fails = 0
      this.met()
      this.set('synced')
    } catch (e) {
      if (signal.aborted) return
      if (e instanceof SignInNeeded) this.set('signin')
      else if (e instanceof Refused) this.set(REFUSALS[e.message] ?? 'refused')
      else this.set('offline')
      this.soon(Math.min(60000, 2000 * 2 ** this.fails++))
    } finally {
      this.running = false
      if (this.again) {
        this.again = false
        this.soon(0)
      }
    }
  }

  /** Holds a request open so that changes from other devices show up at once. */
  private async listen() {
    const { signal } = this.abort
    const pause = (ms: number) =>
      new Promise<void>((done) => {
        const t = setTimeout(done, ms)
        signal.addEventListener(
          'abort',
          () => {
            clearTimeout(t)
            done()
          },
          { once: true },
        )
      })
    while (!signal.aborted) {
      if (this.state !== 'synced') {
        await pause(1000)
        continue
      }
      try {
        const cursor = await this.link.wait(this.store.meta, signal)
        if (cursor !== this.store.meta.cursor && !signal.aborted) {
          this.soon(0)
          await pause(300)
        } else if (!this.store.pending.size && !signal.aborted) this.met()
      } catch {
        if (!signal.aborted) {
          this.soon(1000)
          await pause(3000)
        }
      }
    }
  }
}
