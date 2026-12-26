// The key of an encrypted journal: how it is locked and unlocked, and how a journal is moved to and from encryption.
// spec/lock.json has cases that the Android app must get the same answers for.
import type { Http } from './http'
import {
  type Bytes,
  fromBase64,
  hex,
  hmac,
  hmacKey,
  isServers,
  type Keys,
  keysFrom,
  SealedLink,
  toBase64,
} from './seal'
import { fromPassword, type Kdf, newKdf, type Secrets } from './secret'
import { type Rec, Store } from './store'
import { exchange, type Link } from './sync'

/** What a device keeps of an encrypted journal's key. */
export interface Held extends Keys {
  /** Shows the server that this device has the key. */
  proof: string
}
export async function hold(journalKey: Bytes): Promise<Held> {
  const proof = hex(new Uint8Array(await hmac(await hmacKey(journalKey), 'dotbook proof v1')))
  return { ...(await keysFrom(journalKey)), proof }
}

// ---- locks ----

type By = 'password' | 'recovery' | 'passkey'
const FORMAT = '1'
const NONCE = 12
const about = (by: By) => new TextEncoder().encode(`dotbook lock v1\n${by}`)
const aes = (raw: Bytes) => crypto.subtle.importKey('raw', raw, 'AES-GCM', false, ['encrypt', 'decrypt'])

export class WrongLock extends Error {
  constructor() {
    super('wrong_lock')
  }
}

export async function lock(unlock: Bytes, by: By, journalKey: Bytes): Promise<string> {
  const iv = crypto.getRandomValues(new Uint8Array(NONCE))
  const box = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: about(by) },
    await aes(unlock),
    journalKey,
  )
  return FORMAT + toBase64(new Uint8Array([...iv, ...new Uint8Array(box)]))
}

export async function openLock(unlock: Bytes, by: By, locked: string): Promise<Bytes> {
  try {
    if (locked[0] !== FORMAT) throw new WrongLock()
    const all = fromBase64(locked.slice(1))
    const how = { name: 'AES-GCM', iv: all.subarray(0, NONCE), additionalData: about(by) }
    const key = new Uint8Array(await crypto.subtle.decrypt(how, await aes(unlock), all.subarray(NONCE)))
    if (key.length !== 32) throw new WrongLock()
    return key
  } catch {
    throw new WrongLock()
  }
}

// ---- the recovery code ----

/** No I, L, O and U, which are easy to mistake or to make words with. */
const LETTERS = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'
const LONG = 28

/** 140 random bits, in groups of four. */
export const newRecoveryCode = () =>
  Array.from(
    crypto.getRandomValues(new Uint8Array(LONG)),
    (b, i) => (i && i % 4 === 0 ? '-' : '') + LETTERS[b & 31],
  ).join('')

export class Mistyped extends Error {
  constructor() {
    super('mistyped')
  }
}
export const cleanCode = (typed: string) =>
  typed.toUpperCase().replace(/[\s-]/g, '').replaceAll('O', '0').replace(/[IL]/g, '1')

/** For what is random enough to need no slow hash. */
export async function fromRoot(random: Bytes): Promise<Secrets> {
  const root = await hmacKey(random)
  return {
    secret: hex(new Uint8Array(await hmac(root, 'dotbook sign-in v1'))),
    unlock: new Uint8Array(await hmac(root, 'dotbook unlock v1')),
  }
}
export async function fromCode(typed: string): Promise<Secrets> {
  const code = cleanCode(typed)
  if (code.length !== LONG || [...code].some((c) => !LETTERS.includes(c))) throw new Mistyped()
  return fromRoot(new TextEncoder().encode(code))
}

// ---- with the server ----

/** What a password is turned into for the server, with the journal's key locked by it. */
export async function newLock(password: string, journalKey: Bytes, kdf: Kdf = newKdf()) {
  const s = await fromPassword(password, kdf)
  return { kdf, secret: s.secret, lock: await lock(s.unlock, 'password', journalKey) }
}
export async function newRecovery(code: string, journalKey: Bytes) {
  const s = await fromCode(code)
  return { recovery: s.secret, recoveryLock: await lock(s.unlock, 'recovery', journalKey) }
}

export interface KeyInfo {
  kdf: Kdf
  /** Whether the journal has another password than the account. */
  own: boolean
}
export const keyInfo = (http: Http) => http.call<KeyInfo>('GET', '/api/key')

/** Gets the journal's key with its password or the recovery code. secret is what the server checked. */
export async function getKey(http: Http, by: { password: string } | { code: string }) {
  if ('code' in by) {
    const s = await fromCode(by.code)
    const out = await http.call<{ lock: string }>('POST', '/api/key', { recovery: s.secret })
    return { key: await openLock(s.unlock, 'recovery', out.lock), secret: s.secret }
  }
  const s = await fromPassword(by.password, (await keyInfo(http)).kdf)
  const out = await http.call<{ lock: string }>('POST', '/api/key', { secret: s.secret })
  return { key: await openLock(s.unlock, 'password', out.lock), secret: s.secret }
}

export const prove = (http: Http, held: Held) => http.call('POST', '/api/key/proof', { proof: held.proof })

// ---- turning encryption on and off ----

/** Sends a whole journal to a new one, as it is. The settled conflicts and deleted entries go along. */
async function fill(from: Store, to: Link, sealed: boolean, signal: AbortSignal) {
  const copy = new Store(from.clock, { load: async () => ({ recs: [], pending: [] }), save: async () => {} })
  for (const r of structuredClone([...from.recs.values()]) as Rec[]) {
    if (r.type === 'conflict') {
      if (!r.f.value?.[0]) continue // settled and erased
      if (sealed && isServers(r.id)) r.id = 'x' + r.id.slice(1) // the server wrote it, but the new one is ours
    }
    const f = Object.fromEntries(Object.entries(r.f).map(([k, [v, ts]]) => [k, { v, ts, base: '*' }]))
    copy.recs.set(r.id, r)
    copy.pending.set(r.id, { id: r.id, type: r.type, f })
  }
  await exchange(copy, to, signal)
}

/**
 * Puts a new journal in the place of the one that `link` goes to. With keys the new one is encrypted. The server deletes
 * the old one, but only if nothing was added to it meanwhile; otherwise this sends what was added too, and tries again.
 */
export async function move(
  store: Store,
  link: Link,
  http: Http,
  current: string,
  to: { held: Held; keys: object } | null,
  signal: AbortSignal,
) {
  await exchange(store, link, signal)
  const { journal } = await http.call<{ journal: string }>('POST', '/api/move', {})
  const plain = http.filling(journal)
  const target = to ? new SealedLink(plain, to.held) : plain
  for (let n = 0; ; n++) {
    await fill(store, target, !!to, signal)
    try {
      await http.call('POST', `/api/move/${journal}/finish`, { ...store.meta, current, keys: to?.keys })
      return
    } catch (e) {
      if (!(e instanceof Error) || e.message !== 'behind' || n > 4) throw e
      await exchange(store, link, signal)
    }
  }
}

/** Everything the server keeps about a new key: locked by the password and by the code, and what proves that a device has it. */
export async function keysToKeep(held: Held, journalKey: Bytes, password: string, code: string, kdf?: Kdf) {
  return {
    ...(await newLock(password, journalKey, kdf)),
    ...(await newRecovery(code, journalKey)),
    proof: held.proof,
  }
}
