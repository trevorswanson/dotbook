// The local copy of the journal, and the list of changes the server hasn't confirmed.
import { type Clock, stampMs, stampNode } from './clock'

export type Value = string | number | boolean | null
export type Fields = Record<string, [Value, string]>
export interface Rec {
  id: string
  type: string
  f: Fields
}
export interface Pending {
  id: string
  type: string
  f: Record<string, { v: Value; ts: string; base: string }>
}
export interface Meta {
  epoch: string
  cursor: number
}
export interface Edit {
  id: string
  type: string
  f: Record<string, Value>
}

/** Where the local copy is saved. save must write all of it or none, and saves must land in the order of the calls. */
export interface Disk {
  load(): Promise<{ recs: Rec[]; pending: Pending[]; meta?: Meta }>
  save(change: { recs: Rec[]; pending: Pending[]; settled: string[]; meta?: Meta }): Promise<void>
}

export class Store {
  recs = new Map<string, Rec>()
  pending = new Map<string, Pending>()
  meta: Meta = { epoch: '', cursor: 0 }
  private listeners = new Set<(mine: boolean) => void>()
  private saving: Promise<void> = Promise.resolve()
  onSaveError: (e: unknown) => void = () => {}

  constructor(
    public clock: Clock,
    private disk: Disk,
  ) {}

  async load() {
    const { recs, pending, meta } = await this.disk.load()
    for (const r of recs) this.recs.set(r.id, r)
    for (const p of pending) this.pending.set(p.id, p)
    if (meta) this.meta = meta
    for (const r of recs) for (const [, ts] of Object.values(r.f)) this.clock.saw(ts)
  }

  /** mine is true for an edit made here, false for news from elsewhere. */
  subscribe(fn: (mine: boolean) => void) {
    this.listeners.add(fn)
    return () => void this.listeners.delete(fn)
  }
  private tell(mine: boolean) {
    for (const fn of this.listeners) fn(mine)
  }

  private persist(ids: Iterable<string>, settled: string[] = []) {
    const list = [...ids]
    const change = structuredClone({
      recs: list.flatMap((id) => this.recs.get(id) ?? []),
      pending: list.flatMap((id) => this.pending.get(id) ?? []),
      settled,
      meta: this.meta,
    })
    // Handed over right away, not after the save before it: the page may be closed in the next moment. The disk keeps the order.
    const save = this.disk.save(change).catch((e) => this.onSaveError(e))
    this.saving = Promise.all([this.saving, save]).then(() => {})
  }
  saved() {
    return this.saving
  }

  get(id: string, field: string): Value | undefined {
    return this.recs.get(id)?.f[field]?.[0]
  }

  /** Makes edits that belong together under one stamp. Returns a function that takes them back. */
  edit(edits: Edit[]): () => void {
    const ts = this.clock.next()
    const undo: Edit[] = []
    const touched = new Set<string>()
    for (const { id, type, f } of edits) {
      const rec = this.recs.get(id) ?? { id, type, f: {} }
      const back: Record<string, Value> = {}
      const isNew = !this.recs.has(id)
      const p = this.pending.get(id) ?? { id, type, f: {} }
      for (const [k, v] of Object.entries(f)) {
        const cur = rec.f[k]
        if ((cur?.[0] ?? null) === v) continue
        back[k] = cur?.[0] ?? null
        p.f[k] = { v, ts, base: p.f[k]?.base ?? cur?.[1] ?? '' }
        rec.f[k] = [v, ts]
        touched.add(id)
      }
      if (!touched.has(id)) continue
      this.recs.set(id, rec)
      this.pending.set(id, p)
      undo.push({ id, type, f: isNew ? { deleted: true } : back })
    }
    if (touched.size) {
      this.persist(touched)
      this.tell(true)
    }
    return () => void this.edit(undo.reverse())
  }

  /** What to send: a snapshot, so edits made while it travels aren't mistaken for delivered ones. */
  outgoing(limit: number): Pending[] {
    return structuredClone([...this.pending.values()].slice(0, limit))
  }

  /** Takes in a reply. sent is what the server now has. */
  receive(recs: Rec[], sent: Pending[], meta: Meta) {
    const touched = new Set<string>()
    const settled: string[] = []
    let news = false
    for (const s of sent) {
      const p = this.pending.get(s.id)
      if (!p) continue
      for (const [k, { ts }] of Object.entries(s.f)) {
        if (p.f[k]?.ts === ts) delete p.f[k]
        else if (p.f[k]) p.f[k].base = ts // edited again meanwhile, on top of what was sent
      }
      if (Object.keys(p.f).length) touched.add(s.id)
      else {
        this.pending.delete(s.id)
        settled.push(s.id)
      }
    }
    for (const r of recs)
      if (this.merge(r)) {
        touched.add(r.id)
        news = true
      }
    const moved = meta.cursor !== this.meta.cursor || meta.epoch !== this.meta.epoch
    this.meta = meta
    if (touched.size || settled.length || moved) this.persist(touched, settled)
    if (news || settled.length) this.tell(false)
  }

  private merge(r: Rec): boolean {
    const mine = this.recs.get(r.id)
    if (!mine) {
      this.recs.set(r.id, r)
      for (const [, ts] of Object.values(r.f)) this.clock.saw(ts)
      return true
    }
    let changed = false
    for (const [k, [v, ts]] of Object.entries(r.f)) {
      this.clock.saw(ts)
      if (mine.f[k] && mine.f[k][1] >= ts) continue
      mine.f[k] = [v, ts]
      changed = true
    }
    return changed
  }

  /** The server has another history (a restored backup): send it everything and read it from the start. */
  startOver(epoch: string) {
    for (const r of this.recs.values()) {
      if (r.type === 'conflict' && !r.f.resolved) continue
      const p = this.pending.get(r.id) ?? { id: r.id, type: r.type, f: {} }
      for (const [k, [v, ts]] of Object.entries(r.f)) {
        if (r.type === 'conflict' && k !== 'resolved') continue
        p.f[k] ??= { v, ts, base: '*' }
      }
      this.pending.set(r.id, p)
    }
    this.meta = { epoch, cursor: 0 }
    this.persist(this.pending.keys())
  }

  /** This device's clock was ahead: stamp what hasn't been delivered again, in the same order. */
  restamp(serverNow: number) {
    this.clock.reset(serverNow)
    const late: { p: Pending; k: string; ts: string }[] = []
    for (const p of this.pending.values()) {
      for (const [k, c] of Object.entries(p.f)) if (stampMs(c.ts) > serverNow) late.push({ p, k, ts: c.ts })
    }
    late.sort((a, b) => (a.ts < b.ts ? -1 : a.ts > b.ts ? 1 : 0))
    let was = ''
    let now = ''
    for (const { p, k, ts } of late) {
      if (ts !== was) [was, now] = [ts, this.clock.next()]
      const rec = this.recs.get(p.id)
      if (rec?.f[k]?.[1] === ts) rec.f[k][1] = now
      p.f[k].ts = now
    }
    this.persist(new Set(late.map((l) => l.p.id)))
  }

  /** Another tab of this browser changed something. */
  absorb(recs: Rec[], pending: Pending[]) {
    for (const r of recs) this.merge(r)
    for (const p of pending) {
      const mine = this.pending.get(p.id) ?? { id: p.id, type: p.type, f: {} }
      for (const [k, c] of Object.entries(p.f)) if (!mine.f[k] || mine.f[k].ts < c.ts) mine.f[k] = c
      this.pending.set(p.id, mine)
    }
    if (recs.length || pending.length) this.tell(false)
  }

  isMine(ts: string) {
    return stampNode(ts) === this.clock.node
  }
}
