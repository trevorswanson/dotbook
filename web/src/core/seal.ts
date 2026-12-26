// Encrypts what goes to the server and decrypts what comes back, for a journal that the server must not be able to read.
// The local copy stays as it is. spec/seal.json has cases that the Android app must get the same answers for.
import type { Fields, Meta, Pending, Rec, Value } from './store'
import { type Link, Refused, type SyncReply } from './sync'

/** Both are made from the journal's key. Scripts can use them, but can't read them. */
export interface Keys {
  values: CryptoKey
  names: CryptoKey
}

/** What came from the server can't be decrypted: it was changed, or it is from a newer app or another key. */
export class Unreadable extends Refused {}
/** Nothing in a record can be decrypted, as with one from another key. */
class OtherKey extends Unreadable {}

export type Bytes = Uint8Array<ArrayBuffer>
const FORMAT = '1'
const STEP = 128
const NONCE = 12
const text = new TextEncoder()
const words = new TextDecoder('utf-8', { fatal: true })
export const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('')

export const hmacKey = (raw: BufferSource) =>
  crypto.subtle.importKey('raw', raw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign'])
export const hmac = async (key: CryptoKey, s: string) => crypto.subtle.sign('HMAC', key, text.encode(s))

export const newJournalKey = () => crypto.getRandomValues(new Uint8Array(32))

export async function keysFrom(journalKey: Bytes): Promise<Keys> {
  const root = await hmacKey(journalKey)
  return {
    values: await crypto.subtle.importKey('raw', await hmac(root, 'dotbook values v1'), 'AES-GCM', false, [
      'encrypt',
      'decrypt',
    ]),
    names: await hmacKey(await hmac(root, 'dotbook names v1')),
  }
}

/** What the server knows a record or a field by. The same field of two records has two codes. */
const code = async (keys: Keys, letter: string, name: string) =>
  letter + hex(new Uint8Array(await hmac(keys.names, name)).subarray(0, 15))
export const recordCode = (keys: Keys, id: string) => code(keys, 'r', `id\n${id}`)
export const fieldCode = (keys: Keys, id: string, field: string) => code(keys, 'f', `field\n${id}\n${field}`)

/** Ties a value to its place and time, so that the server can't put it anywhere else. */
const place = (record: string, field: string, ts: string) => text.encode(`dotbook v1\n${record}\n${field}\n${ts}`)

/** One value, with what it is a value of. That way each can be read by itself, and the server needs to know nothing. */
export interface Sealed {
  id: string
  type: string
  field: string
  v: Value
}

export async function seal(keys: Keys, what: Sealed, record: string, field: string, ts: string): Promise<string> {
  const plain = text.encode(JSON.stringify([what.id, what.type, what.field, what.v]))
  // Spaces after JSON mean nothing, and hide how long it is.
  const padded = new Uint8Array(Math.ceil(plain.length / STEP) * STEP).fill(32)
  padded.set(plain)
  const iv = crypto.getRandomValues(new Uint8Array(NONCE))
  const additionalData = place(record, field, ts)
  const box = await crypto.subtle.encrypt({ name: 'AES-GCM', iv, additionalData }, keys.values, padded)
  const all = new Uint8Array(NONCE + box.byteLength)
  all.set(iv)
  all.set(new Uint8Array(box), NONCE)
  return FORMAT + toBase64(all)
}

export async function open(keys: Keys, v: Value, record: string, field: string, ts: string): Promise<Sealed> {
  if (typeof v !== 'string' || v[0] !== FORMAT) throw new Unreadable(`${record} is in a format that is not known here`)
  try {
    const all = fromBase64(v.slice(1))
    const additionalData = place(record, field, ts)
    const iv = all.subarray(0, NONCE)
    const plain = await crypto.subtle.decrypt({ name: 'AES-GCM', iv, additionalData }, keys.values, all.subarray(NONCE))
    const [id, type, name, value] = JSON.parse(words.decode(plain))
    return { id, type, field: name, v: value }
  } catch {
    throw new OtherKey(`${record} can't be decrypted`)
  }
}

export function toBase64(b: Uint8Array) {
  let s = ''
  for (let i = 0; i < b.length; i += 8192) s += String.fromCharCode(...b.subarray(i, i + 8192))
  return btoa(s).replaceAll('+', '-').replaceAll('/', '_').replaceAll('=', '')
}
export const fromBase64 = (s: string) =>
  Uint8Array.from(atob(s.replaceAll('-', '+').replaceAll('_', '/')), (c) => c.charCodeAt(0))

/** The server writes conflicts in an encrypted journal under such an id, around a value that it can't read. */
export const isServers = (id: string) => /^c[0-9a-f]{20}$/.test(id)

/** The fields with a person's words. Only these are worth offering back after a conflict. */
const isProse = (type: string, field: string) =>
  type === 'item' ? field === 'text' || field === 'body' : type === 'review' && /^a[1-4]$/.test(field)

export async function sealChange(keys: Keys, p: Pending): Promise<Pending> {
  if (p.type === 'conflict' && isServers(p.id)) return p // only that it was settled
  const id = await recordCode(keys, p.id)
  const f: Pending['f'] = {}
  for (const [field, c] of Object.entries(p.f)) {
    const name = await fieldCode(keys, p.id, field)
    f[name] = { ...c, v: await seal(keys, { id: p.id, type: p.type, field, v: c.v }, id, name, c.ts) }
  }
  return { id, type: 'x', f }
}

export async function openRecord(keys: Keys, r: Rec): Promise<Rec> {
  if (r.type === 'conflict' && isServers(r.id)) return openConflict(keys, r)
  if (r.type !== 'x') throw new Unreadable(`${r.id} is not encrypted`)
  const f: Fields = {}
  let whose: Sealed | undefined
  let failed: unknown
  for (const [field, [v, ts]] of Object.entries(r.f)) {
    const o = await open(keys, v, r.id, field, ts).catch((e) => {
      if (!(e instanceof OtherKey)) throw e
      failed = e
    })
    if (!o) continue
    whose ??= o
    f[o.field] = [o.v, ts]
  }
  if (failed) throw whose ? new Unreadable(`a part of ${r.id} can't be decrypted`) : failed
  if (!whose) throw new Unreadable(`${r.id} is empty`)
  return { id: whose.id, type: whose.type, f }
}

async function openConflict(keys: Keys, r: Rec): Promise<Rec> {
  const { item, field, value, ts, at, resolved } = r.f
  // The words are erased some time after it was settled.
  if (!value?.[0]) return { id: r.id, type: r.type, f: { resolved: [true, resolved?.[1] ?? value?.[1] ?? ''] } }
  const o = await open(keys, value[0], String(item?.[0]), String(field?.[0]), String(ts?.[0]))
  return {
    id: r.id,
    type: r.type,
    f: {
      item: [o.id, item[1]],
      field: [o.field, field[1]],
      value: [o.v, value[1]],
      at,
      resolved: isProse(o.type, o.field) ? resolved : [true, resolved[1]],
    },
  }
}

/** Sits between the sync engine and the network. */
export class SealedLink implements Link {
  constructor(
    private link: Link,
    private keys: Keys & { proof: string },
  ) {}
  async sync(body: Parameters<Link['sync']>[0], signal: AbortSignal): Promise<SyncReply> {
    const changes = await Promise.all(body.changes.map((p) => sealChange(this.keys, p)))
    const reply = await this.link.sync({ ...body, changes, sealed: true, proof: this.keys.proof }, signal)
    const records = await Promise.all(
      reply.records.map((r) =>
        openRecord(this.keys, r).catch((e) => {
          // This is the right key, so that is something older apps could leave behind with the key from before. Whoever wrote
          // it has sent it again with this one.
          if (!reply.proven || !(e instanceof OtherKey)) throw e
          console.warn(`${e.message}, so it was left out`)
        }),
      ),
    )
    return { ...reply, records: records.filter((r) => !!r) }
  }
  wait(meta: Meta, signal: AbortSignal) {
    return this.link.wait(meta, signal)
  }
}
