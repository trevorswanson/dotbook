// Two devices against the real server. Build it first: (cd server && go build -o ../build/dotbook .)
import { type ChildProcess, spawn } from 'node:child_process'
import { cpSync, existsSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs'
import { createServer } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { afterAll, beforeAll, describe, expect, it } from 'vitest'
import { Clock } from '../src/core/clock'
import { MemoryDisk } from '../src/core/disk'
import { Http } from '../src/core/http'
import { Journal } from '../src/core/journal'
import { getKey, type Held, hold, keyInfo, keysToKeep, move, newRecoveryCode, prove } from '../src/core/lock'
import { newJournalKey, SealedLink, Unreadable } from '../src/core/seal'
import { fromPassword, newKdf } from '../src/core/secret'
import { Store } from '../src/core/store'
import { exchange, type Link, Refused, SignInNeeded } from '../src/core/sync'
import { dice, randomEdit, rules } from './rules'

const bin = join(__dirname, '../../build/dotbook')
const today = '2026-12-25'
const page = 'd/' + today
const PASSWORD = 'my own long password'
const signal = new AbortController().signal

class Server {
  proc?: ChildProcess
  dir = mkdtempSync(join(tmpdir(), 'dotbook-'))
  constructor(
    private port: number,
    private sealed = false,
  ) {}
  held?: Held
  code = newRecoveryCode()
  secret = ''
  /** Where the journal is. */
  get folder() {
    return this.sealed ? join(this.dir, 'journals', readdirSync(join(this.dir, 'journals'))[0]) : this.dir
  }
  get url() {
    return `http://127.0.0.1:${this.port}`
  }
  async start() {
    this.proc = spawn(bin, {
      env: { DOTBOOK_DATA: this.dir, DOTBOOK_PASSWORD: 'a long password', DOTBOOK_ADDR: `127.0.0.1:${this.port}` },
      stdio: 'ignore',
    })
    for (let i = 0; i < 100; i++) {
      try {
        if ((await fetch(this.url + '/healthz')).ok) break
      } catch {
        if (i === 99) throw new Error('server did not start')
        await new Promise((r) => setTimeout(r, 30))
      }
    }
    if (this.sealed && !this.held) await this.encrypt()
  }
  async claim() {
    const kdf = newKdf()
    this.secret = (await fromPassword(PASSWORD, kdf)).secret
    const body = { password: 'a long password', username: 'robin', kdf, secret: this.secret, device: 'First' }
    return new Http(this.url, (await new Http(this.url).call<any>('POST', '/api/claim', body)).token)
  }
  async encrypt() {
    const http = await this.claim()
    const store = new Store(new Clock('first'), new MemoryDisk())
    const key = newJournalKey()
    const held = await hold(key)
    const { kdf } = await http.call<any>('POST', '/api/kdf', { username: 'robin' })
    const keys = await keysToKeep(held, key, PASSWORD, this.code, kdf)
    await move(store, http, http, this.secret, { held, keys }, signal)
    this.held = held
  }
  async stop() {
    const p = this.proc!
    const gone = new Promise((r) => p.once('exit', r))
    p.kill()
    await gone
  }
}

class Device {
  disk = new MemoryDisk()
  journal!: Journal
  constructor(
    public http: Http,
    public link: Link,
    public node: string,
    public wall = () => Date.now(),
  ) {}
  static async signIn(s: Server, name: string, wall?: () => number) {
    const who = s.secret ? { username: 'robin', secret: s.secret } : { password: 'a long password' }
    const out = await new Http(s.url).call<any>('POST', '/api/login', { ...who, device: name })
    const http = new Http(s.url, out.token)
    if (s.held) await prove(http, s.held)
    const d = new Device(http, s.held ? new SealedLink(http, s.held) : http, out.device.id, wall)
    await d.open()
    return d
  }
  async open() {
    const store = new Store(new Clock(this.node, this.wall), this.disk)
    await store.load()
    this.journal = new Journal(store, this.wall)
  }
  get store() {
    return this.journal.store
  }
  sync() {
    return exchange(this.store, this.link, signal, this.wall)
  }
  log(text: string, kind: 'task' | 'event' | 'note' = 'task') {
    return this.journal.add(this.journal.read(text, today), kind, page, today).id
  }
  texts(log = page) {
    return this.journal.page(log).map((l) => (l.sign ? (l.sign === 'migrated' ? '> ' : '< ') : '') + l.item.text)
  }
}
const everything = (d: Device) =>
  Object.fromEntries([...d.store.recs].sort().map(([id, r]) => [id, Object.fromEntries(Object.entries(r.f).sort())]))

describe.each([false, true])('encrypted: %s', (sealed) => {
  const server = new Server(sealed ? 18433 : 18431, sealed)
  beforeAll(async () => {
    if (!existsSync(bin)) throw new Error('build the server first')
    await server.start()
  })
  afterAll(async () => {
    await server.stop()
    rmSync(server.dir, { recursive: true })
  })

  async function pair() {
    const phone = await Device.signIn(server, 'Phone')
    const laptop = await Device.signIn(server, 'Laptop')
    return {
      phone,
      laptop,
      both: async () => {
        await phone.sync()
        await laptop.sync()
        await phone.sync()
      },
    }
  }

  describe('two devices, both offline', () => {
    it('random edits on both end up the same on both, and every entry still shows once', async () => {
      const { phone, laptop, both } = await pair()
      phone.journal.addCollection('Fuzz')
      for (let round = 1; round <= 40; round++) {
        const d = dice(round)
        for (const [n, dev] of [phone, laptop].entries())
          for (let k = 0; k < 8; k++) randomEdit(dev.journal, today, d, round * 100 + n * 10 + k)
        await both()
        expect(everything(phone), `round ${round}`).toEqual(everything(laptop))
        for (const dev of [phone, laptop]) expect(rules(dev.journal, today, true), `round ${round}`).toEqual([])
      }
    }, 30000)

    it('keeps what each one wrote', async () => {
      const { phone, laptop, both } = await pair()
      const a = phone.log('From the phone A')
      const b = laptop.log('From the laptop B')
      await both()
      for (const d of [phone, laptop])
        expect([d.journal.item(a)?.text, d.journal.item(b)?.text]).toEqual(['From the phone A', 'From the laptop B'])
      expect(everything(phone)).toEqual(everything(laptop))
    })

    it('finished here, migrated there: one bullet, moved and done', async () => {
      const { phone, laptop, both } = await pair()
      const id = phone.log('Water the ficus')
      await both()
      phone.journal.setDone(id, true)
      laptop.journal.move(id, 'd/2026-12-26', today)
      await both()
      for (const d of [phone, laptop]) {
        expect(d.journal.item(id)).toMatchObject({ log: 'd/2026-12-26', done: expect.any(Number) })
        expect(d.journal.items().filter((i) => i.text === 'Water the ficus')).toHaveLength(1)
        expect(d.texts()).toContain('> Water the ficus')
      }
    })

    it('migrated to different days: the later one wins and nothing is doubled', async () => {
      const { phone, laptop, both } = await pair()
      const id = phone.log('Fix the gate')
      await both()
      phone.journal.move(id, 'd/2026-12-26', today)
      await new Promise((r) => setTimeout(r, 80)) // more than the error in reading the server clock
      laptop.journal.scheduleMonth(id, '2027-02', today)
      await both()
      for (const d of [phone, laptop]) {
        expect(d.texts('f/2027-02')).toContain('Fix the gate')
        expect(d.texts('d/2026-12-26')).not.toContain('Fix the gate')
        expect(d.texts()).toContain('< Fix the gate')
      }
    })

    it('reworded on both: the later one shows and the other is offered back', async () => {
      const { phone, laptop, both } = await pair()
      const id = phone.log('Call plumber')
      await both()
      phone.journal.change(id, { text: 'Call plumber re boiler' })
      await new Promise((r) => setTimeout(r, 80)) // more than the error in reading the server clock
      laptop.journal.change(id, { text: 'Email plumber' })
      await both()
      for (const d of [phone, laptop]) {
        expect(d.journal.item(id)?.text).toBe('Email plumber')
        expect(d.journal.conflicts(id).map((c) => c.value)).toEqual(['Call plumber re boiler'])
      }
      phone.journal.settle(phone.journal.conflicts(id)[0], true)
      await both()
      expect(laptop.journal.item(id)?.text).toBe('Call plumber re boiler')
      expect(laptop.journal.conflicts(id)).toEqual([])
    })

    it('deleted here, edited there: it stays deleted, and undo brings it back with the edit', async () => {
      const { phone, laptop, both } = await pair()
      const id = phone.log('Old idea')
      await both()
      const undo = phone.journal.remove(id)
      laptop.journal.change(id, { text: 'Better idea' })
      await both()
      expect(laptop.journal.item(id)).toBeNull()
      undo()
      await both()
      expect(laptop.journal.item(id)?.text).toBe('Better idea')
    })

    it('the same habit ticked on both is one tick', async () => {
      const { phone, laptop, both } = await pair()
      const h = phone.journal.addHabit('Read', 5)
      await both()
      phone.journal.tick(h, today, true)
      laptop.journal.tick(h, today, true)
      await both()
      expect(laptop.journal.ticks(h, [today])).toBe(1)
    })
  })

  describe('when things go wrong', () => {
    it('a reply that never arrives, then a restart, loses and doubles nothing', async () => {
      const { phone, laptop } = await pair()
      const id = phone.log('Sent but not confirmed')
      // The server gets the push, but the phone never hears back and is closed.
      await phone.link.sync({ protocol: 1, ...phone.store.meta, changes: phone.store.outgoing(500) }, signal)
      await phone.store.saved()
      await phone.open()
      expect(phone.store.pending.size).toBeGreaterThan(0)
      await laptop.sync()
      laptop.journal.change(id, { text: 'Edited after' })
      await laptop.sync()
      await phone.sync()
      expect(phone.journal.item(id)?.text).toBe('Edited after')
      expect(phone.journal.conflicts(id)).toEqual([])
      expect(phone.store.pending.size).toBe(0)
    })

    it('an edit made while another travels is not lost', async () => {
      const { phone, laptop } = await pair()
      const id = phone.log('One')
      const going = phone.sync()
      phone.journal.change(id, { text: 'Two' })
      await going
      await phone.sync()
      await laptop.sync()
      expect(laptop.journal.item(id)?.text).toBe('Two')
      expect(laptop.journal.conflicts(id)).toEqual([])
    })

    it('a clock a year ahead is corrected and does not win every later edit', async () => {
      const fast = await Device.signIn(server, 'Fast clock', () => Date.now() + 365 * 86400_000)
      const laptop = await Device.signIn(server, 'Laptop')
      const id = fast.log('Written in the future')
      fast.journal.setDone(id, true)
      await fast.sync()
      await laptop.sync()
      expect(laptop.journal.item(id)?.done).toBeTruthy()
      await new Promise((r) => setTimeout(r, 30))
      laptop.journal.change(id, { text: 'Edited in the present' })
      await laptop.sync()
      await fast.sync()
      expect(fast.journal.item(id)?.text).toBe('Edited in the present')
    })

    it('more than one page of changes arrives complete', async () => {
      const { phone, laptop } = await pair()
      for (let i = 0; i < 1300; i++) phone.log('Bulk ' + i)
      await phone.sync()
      await laptop.sync()
      expect(laptop.journal.items().filter((i) => i.text.startsWith('Bulk '))).toHaveLength(1300)
    }, 20000)

    it('a removed device is told to sign in and keeps its changes', async () => {
      const phone = await Device.signIn(server, 'Lost phone')
      await phone.http.call('DELETE', '/api/devices/' + phone.node)
      phone.log('Still here')
      await expect(phone.sync()).rejects.toBeInstanceOf(SignInNeeded)
      expect(phone.store.pending.size).toBe(1)
    })

    it('an older backup is restored: devices bring back what it lacks', async () => {
      const s = new Server(sealed ? 18434 : 18432, sealed)
      await s.start()
      const phone = await Device.signIn(s, 'Phone')
      const before = phone.log('Before the backup')
      await phone.sync()
      await s.stop()
      rmSync(join(s.folder, 'backups'), { recursive: true, force: true })
      await s.start() // writes today's backup at start
      await new Promise((r) => setTimeout(r, 300))
      const after = phone.log('After the backup')
      phone.journal.setDone(before, true)
      await phone.sync()
      await s.stop()
      const copy = readdirSync(join(s.folder, 'backups')).find((f) => f.startsWith('daily-'))!
      for (const f of readdirSync(s.folder)) if (f.startsWith('dotbook.db')) rmSync(join(s.folder, f))
      cpSync(join(s.folder, 'backups', copy), join(s.folder, 'dotbook.db'))
      await s.start()
      await phone.sync()
      const fresh = await Device.signIn(s, 'New laptop')
      await fresh.sync()
      expect(fresh.journal.item(after)?.text).toBe('After the backup')
      expect(fresh.journal.item(before)?.done).toBeTruthy()
      expect(fresh.journal.conflicts()).toEqual([])
      await s.stop()
      rmSync(s.dir, { recursive: true })
    }, 20000)
  })

  if (sealed)
    it('the server has nothing to read, and refuses an app that does not encrypt', async () => {
      const phone = await Device.signIn(server, 'Phone')
      const id = phone.log('Only for my own eyes')
      const c = phone.journal.addCollection('Secret plans')
      await phone.sync()
      const seen = JSON.stringify(await phone.http.call('GET', '/api/export'))
      expect(seen).toContain('"type":"x"')
      for (const word of ['Only for my', 'Secret plans', today, id, c]) expect(seen.includes(word), word).toBe(false)
      const old = await Device.signIn(server, 'Old app')
      old.link = old.http
      old.log('Written in an old app')
      await expect(old.sync()).rejects.toThrow(new Refused('sealed'))
      expect(old.store.pending.size).toBe(1)
    })
})

it('reads the server clock from the request alone, not from the encrypting around it', async () => {
  const key = newJournalKey()
  const pause = () => new Promise((r) => setTimeout(r, 400))
  const server = createServer((_, res) =>
    res.end(JSON.stringify({ epoch: 'e', now: Date.now(), cursor: 0, records: [] })),
  )
  await new Promise<void>((r) => server.listen(18437, '127.0.0.1', r))
  const http = new Http('http://127.0.0.1:18437')
  const slow: Link = {
    // Opening a whole journal on a slow phone takes this long, and nothing takes as long before.
    sync: async (body, signal) => {
      const reply = await new SealedLink(http, await hold(key)).sync(body, signal)
      await pause()
      return reply
    },
    wait: () => Promise.reject(new Error()),
  }
  const store = new Store(new Clock('n'), new MemoryDisk())
  await store.load()
  await exchange(store, slow, signal)
  server.close()
  expect(Math.abs(store.clock.offset)).toBeLessThan(100)
})

describe('turning encryption on and off', () => {
  const server = new Server(18435)
  afterAll(async () => {
    await server.stop()
    rmSync(server.dir, { recursive: true })
  })
  /** The bytes of every file of the server, to look for words in. */
  const onDisk = () =>
    (readdirSync(server.dir, { recursive: true, withFileTypes: true }) as any[])
      .filter((f) => f.isFile())
      .map((f) => readFileSync(join(f.parentPath, f.name), 'latin1'))
      .join('')

  it('keeps everything, for every device, and leaves nothing to read on the server', async () => {
    await server.start()
    const first = await server.claim()
    const phone = await Device.signIn(server, 'Phone')
    const laptop = await Device.signIn(server, 'Laptop')
    const both = async () => {
      await phone.sync()
      await laptop.sync()
      await phone.sync()
    }
    const id = phone.log('Water the ficus')
    const clash = phone.log('Call plumber')
    const deleted = phone.log('Old idea')
    phone.journal.addCollection('Secret plans')
    await both()
    phone.journal.remove(deleted)
    phone.journal.change(clash, { text: 'Call plumber re boiler' })
    await new Promise((r) => setTimeout(r, 80))
    laptop.journal.change(clash, { text: 'Email plumber' })
    await both()
    expect(onDisk()).toContain('Water the ficus')

    // While the phone encrypts, the laptop goes on: once in reach of the server, and once not.
    const key = newJournalKey()
    const held = await hold(key)
    const { kdf } = await first.call<any>('POST', '/api/kdf', { username: 'robin' })
    const keys = await keysToKeep(held, key, PASSWORD, server.code, kdf)
    let late = ''
    const filling = phone.http.filling.bind(phone.http)
    phone.http.filling = (j) => {
      const to = filling(j)
      return {
        ...to,
        sync: async (body, s) => {
          if (!late) {
            late = laptop.log('Just in time')
            await laptop.sync()
          }
          return to.sync(body, s)
        },
      }
    }
    await move(phone.store, phone.link, phone.http, server.secret, { held, keys }, signal)
    const offline = laptop.log('Written offline')
    laptop.journal.change(id, { text: 'Water both plants' })
    await expect(laptop.sync()).rejects.toThrow(new Refused('sealed'))

    const words = onDisk()
    for (const w of ['ficus', 'plumber', 'Secret plans', 'Old idea', 'Just in time', id])
      expect(words.includes(w), w).toBe(false)

    phone.link = new SealedLink(phone.http, held)
    await phone.sync()
    // The laptop has only the password.
    expect(await keyInfo(laptop.http)).toEqual({ kdf, own: false })
    const got = await getKey(laptop.http, { password: PASSWORD })
    expect(got.key).toEqual(key)
    expect((await getKey(laptop.http, { code: server.code.toLowerCase() })).key).toEqual(key)
    const its = await hold(got.key)
    await prove(laptop.http, its)
    laptop.link = new SealedLink(laptop.http, its)
    await both()
    for (const d of [phone, laptop]) {
      expect(d.journal.item(id)?.text).toBe('Water both plants')
      expect(d.journal.item(late)?.text).toBe('Just in time')
      expect(d.journal.item(offline)?.text).toBe('Written offline')
      expect(d.journal.item(deleted)).toBeNull()
      expect(d.journal.conflicts().map((c) => c.value)).toEqual(['Call plumber re boiler'])
    }
    expect(everything(phone)).toEqual(everything(laptop))

    // A conflict that the server wrote around encrypted words has to come along when encryption is turned off.
    phone.journal.change(id, { text: 'Water the cactus' })
    await new Promise((r) => setTimeout(r, 80))
    laptop.journal.change(id, { text: 'Water nothing' })
    await both()
    const secret = (await getKey(phone.http, { password: PASSWORD })).secret
    await move(phone.store, phone.link, phone.http, secret, null, signal)
    await expect(laptop.sync()).rejects.toThrow(new Refused('not_sealed'))
    const fresh = await Device.signIn(server, 'Fresh')
    await fresh.sync()
    expect(fresh.journal.item(id)?.text).toBe('Water nothing')
    expect(
      fresh.journal
        .conflicts()
        .map((c) => c.value)
        .sort(),
    ).toEqual(['Call plumber re boiler', 'Water the cactus'])
    for (const d of [phone, laptop]) {
      d.link = d.http
      await d.sync()
      expect(d.journal.conflicts()).toHaveLength(2)
    }
  }, 20000)
})

describe('giving an encrypted journal a new key', () => {
  const server = new Server(18438, true)
  beforeAll(() => server.start())
  afterAll(async () => {
    await server.stop()
    rmSync(server.dir, { recursive: true })
  })
  async function newKey(d: Device) {
    const key = newJournalKey()
    const held = await hold(key)
    const { kdf } = await d.http.call<any>('POST', '/api/kdf', { username: 'robin' })
    const keys = await keysToKeep(held, key, PASSWORD, server.code, kdf)
    await move(d.store, d.link, d.http, server.secret, { held, keys }, signal)
    d.link = new SealedLink(d.http, held)
    server.held = held
  }
  /** Another tab is the same device to the server, but learns about a new key later. */
  async function tabOf(d: Device) {
    const tab = new Device(d.http, d.link, d.node + 'b')
    await tab.open()
    await tab.sync()
    return tab
  }

  it('takes nothing more that is encrypted with the old one, also from the same device', async () => {
    const first = await Device.signIn(server, 'First tab')
    const id = first.log('Water the ficus')
    await first.sync()
    const tab = await tabOf(first)
    await newKey(first)
    const late = tab.log('Written in the other tab')
    await expect(tab.sync()).rejects.toThrow(new Refused('sealed'))
    await first.sync()
    tab.link = first.link
    await tab.sync()
    const fresh = await Device.signIn(server, 'Fresh')
    await fresh.sync()
    expect(fresh.journal.item(id)?.text).toBe('Water the ficus')
    expect(fresh.journal.item(late)?.text).toBe('Written in the other tab')
  })

  it('goes on where an older app put something that nothing can read', async () => {
    const first = await Device.signIn(server, 'First tab')
    const id = first.log('Buy soil')
    await first.sync()
    const tab = await tabOf(first)
    await newKey(first)
    tab.log('Lost in the old key')
    // Apps from before this was found don't say which key they use.
    const { http } = first
    const old = { sync: (b: any, s: AbortSignal) => http.sync({ ...b, proof: undefined }, s), wait: http.wait }
    tab.link = new SealedLink(old, (tab.link as any).keys)
    await expect(tab.sync()).rejects.toThrow(Unreadable)

    await first.sync()
    tab.link = first.link
    await tab.sync()
    const fresh = await Device.signIn(server, 'Fresh')
    await fresh.sync()
    await first.sync()
    expect(fresh.journal.item(id)?.text).toBe('Buy soil')
    expect(fresh.texts()).toContain('Lost in the old key')
    for (const d of [first, tab]) expect(everything(d)).toEqual(everything(fresh))

    // The next new key leaves it behind.
    await newKey(fresh)
    const clean = await Device.signIn(server, 'Clean')
    const { records } = await clean.http.sync(
      { protocol: 1, epoch: '', cursor: 0, changes: [], sealed: true, proof: server.held!.proof },
      signal,
    )
    expect(records).toHaveLength(fresh.store.recs.size)
  })
})

it('a device empties what was deleted a month ago, as the server does', async () => {
  let now = Date.now()
  const d = new Device(null!, null!, 'phone', () => now)
  await d.open()
  const [old, kept, back] = [d.log('Old secret'), d.log('Kept'), d.log('Brought back')]
  d.journal.remove(old)
  d.journal.remove(back)()
  now += 31 * 86400_000
  const recent = d.log('Deleted lately')
  d.journal.remove(recent)
  expect(d.journal.erase(now - 30 * 86400_000)).toBe(1)
  expect([old, kept, back, recent].map((id) => d.store.get(id, 'text'))).toEqual([
    '',
    'Kept',
    'Brought back',
    'Deleted lately',
  ])
  expect(d.journal.erase(now - 30 * 86400_000)).toBe(0)
})
