import type { Held } from './lock'
import type { Disk, Meta, Pending, Rec } from './store'

const done = (t: IDBTransaction) =>
  new Promise<void>((ok, no) => {
    t.oncomplete = () => ok()
    t.onerror = t.onabort = () => no(t.error)
  })
const result = <T>(r: IDBRequest<T>) =>
  new Promise<T>((ok, no) => {
    r.onsuccess = () => ok(r.result)
    r.onerror = () => no(r.error)
  })

/** The browser's own database. Tabs of the same browser share it and tell each other what they changed. */
export class IdbDisk implements Disk {
  private db?: IDBDatabase
  private channel: BroadcastChannel | null = null
  onOtherTab: (recs: Rec[], pending: Pending[]) => void = () => {}
  constructor(private name = 'dotbook') {}

  private async open() {
    if (this.db) return
    const open = indexedDB.open(this.name, 1)
    open.onupgradeneeded = () => {
      open.result.createObjectStore('recs', { keyPath: 'id' })
      open.result.createObjectStore('pending', { keyPath: 'id' })
      open.result.createObjectStore('meta')
    }
    this.db = await result(open)
    this.db.onversionchange = () => this.db?.close()
    if (typeof BroadcastChannel !== 'undefined') {
      this.channel = new BroadcastChannel(this.name)
      this.channel.onmessage = (e) => this.onOtherTab(e.data.recs, e.data.pending)
    }
  }
  async load() {
    await this.open()
    const t = this.db!.transaction(['recs', 'pending', 'meta'])
    const [recs, pending, meta] = await Promise.all([
      result<Rec[]>(t.objectStore('recs').getAll()),
      result<Pending[]>(t.objectStore('pending').getAll()),
      result<Meta>(t.objectStore('meta').get('meta')),
    ])
    return { recs, pending, meta }
  }
  async save(c: { recs: Rec[]; pending: Pending[]; settled: string[]; meta?: Meta }) {
    const t = this.db!.transaction(['recs', 'pending', 'meta'], 'readwrite')
    for (const r of c.recs) t.objectStore('recs').put(r)
    for (const p of c.pending) t.objectStore('pending').put(p)
    for (const id of c.settled) t.objectStore('pending').delete(id)
    if (c.meta) t.objectStore('meta').put(c.meta, 'meta')
    t.commit?.() // so that it is finished even if the page is closed now
    await done(t)
    this.channel?.postMessage({ recs: c.recs, pending: c.pending })
  }
  /** The keys of an encrypted journal. The browser keeps them in a form that no script can read. */
  async keys(): Promise<Held | null> {
    await this.open()
    return (await result<Held | undefined>(this.db!.transaction('meta').objectStore('meta').get('keys'))) ?? null
  }
  async saveKeys(keys: Held | null) {
    await this.open()
    const t = this.db!.transaction('meta', 'readwrite')
    if (keys) t.objectStore('meta').put(keys, 'keys')
    else t.objectStore('meta').delete('keys')
    await done(t)
  }
  async erase() {
    this.channel?.close()
    this.db?.close()
    await result(indexedDB.deleteDatabase(this.name) as IDBRequest)
  }
}

/** For tests. */
export class MemoryDisk implements Disk {
  recs = new Map<string, Rec>()
  pending = new Map<string, Pending>()
  meta?: Meta
  async load() {
    return structuredClone({ recs: [...this.recs.values()], pending: [...this.pending.values()], meta: this.meta })
  }
  async save(c: { recs: Rec[]; pending: Pending[]; settled: string[]; meta?: Meta }) {
    for (const r of c.recs) this.recs.set(r.id, r)
    for (const p of c.pending) this.pending.set(p.id, p)
    for (const id of c.settled) this.pending.delete(id)
    if (c.meta) this.meta = c.meta
  }
}
