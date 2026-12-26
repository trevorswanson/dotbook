// Passkeys: making and using one, the secret that opens an encrypted journal with it, and handing that journal's key to
// the Android app, which opens the browser for this. spec/handoff.json has a case for the last part.
import type { Http } from './http'
import { fromRoot } from './lock'
import { type Bytes, fromBase64, hmac, hmacKey, toBase64 } from './seal'
import type { Secrets } from './secret'

const text = new TextEncoder()
/** Makes the passkey's own secret (its PRF) one for Dotbook. Changing it would make every copy of a key useless. */
const PRF = { prf: { eval: { first: text.encode('dotbook passkey v1') } } }

export const canUse = (origin?: string) =>
  origin === location.origin && 'PublicKeyCredential' in window && !!globalThis.crypto?.subtle

/** Someone pressed Cancel, waited too long, or has no passkey for this site. */
export class NotUsed extends Error {
  constructor() {
    super('not_used')
  }
}
const asked = async (c: Promise<Credential | null>) => {
  try {
    const got = await c
    if (got) return got as PublicKeyCredential
  } catch (e) {
    if (e instanceof DOMException && e.name === 'InvalidStateError') throw new Error('taken')
    console.warn(e)
  }
  throw new NotUsed()
}

/** Go reads bytes in this form. */
const plain = (b: ArrayBuffer) => btoa(Array.from(new Uint8Array(b), (x) => String.fromCharCode(x)).join(''))

async function secretsOf(c: PublicKeyCredential): Promise<Secrets | null> {
  const made = c.getClientExtensionResults().prf?.results?.first
  if (!made) return null
  const raw = ArrayBuffer.isView(made)
    ? new Uint8Array(made.buffer, made.byteOffset, made.byteLength)
    : new Uint8Array(made)
  return fromRoot(new Uint8Array(raw))
}

interface Challenge {
  challenge: string
  site: string
}

/** Makes a passkey for an account. Returns its id, and whether it can open an encrypted journal. */
export async function make(
  http: Http,
  account: { id: string; username: string },
  current: string,
  name: string,
  others: string[],
) {
  const { challenge, site } = await http.call<Challenge>('POST', '/api/passkeys/new', { current })
  const c = await asked(
    navigator.credentials.create({
      publicKey: {
        rp: { id: site, name: 'Dotbook' },
        user: { id: text.encode(account.id), name: account.username, displayName: account.username },
        challenge: fromBase64(challenge),
        pubKeyCredParams: [-7, -8, -257].map((alg) => ({ type: 'public-key', alg })),
        authenticatorSelection: { residentKey: 'required', requireResidentKey: true, userVerification: 'required' },
        excludeCredentials: others.map((id) => ({ type: 'public-key', id: fromBase64(id) })),
        extensions: PRF,
      },
    }),
  )
  const r = c.response as AuthenticatorAttestationResponse
  const key = r.getPublicKey()
  if (!key) throw new Error('wrong_passkey')
  await http.call('POST', '/api/passkeys', {
    challenge,
    id: c.id,
    name,
    client: plain(r.clientDataJSON),
    data: plain(r.getAuthenticatorData()),
    key: plain(key),
  })
  return { id: c.id, opens: !!c.getClientExtensionResults().prf?.enabled }
}

/** Lets someone use a passkey: any that they have here, or the one with this id. */
async function use({ challenge, site }: Challenge, id?: string) {
  const c = await asked(
    navigator.credentials.get({
      publicKey: {
        rpId: site,
        challenge: fromBase64(challenge),
        userVerification: 'required',
        allowCredentials: id ? [{ type: 'public-key', id: fromBase64(id) }] : [],
        extensions: PRF,
      },
    }),
  )
  return { c, secrets: await secretsOf(c) }
}

/** The secrets of a passkey that was just made, or null when it can't make any. */
export const secretsFrom = async (id: string) =>
  (await use({ challenge: toBase64(crypto.getRandomValues(new Uint8Array(32))), site: location.hostname }, id)).secrets

/** Signs in. The answer has the locked key of an encrypted journal, if this passkey opens it. */
export async function finish<T>(http: Http, from: Challenge | null, more: object) {
  const start = from ?? (await http.call<Challenge>('POST', '/api/passkey/start', {}))
  const { c, secrets } = await use(start)
  const r = c.response as AuthenticatorAssertionResponse
  const out = await http.call<T & { lock: string }>('POST', '/api/passkey/finish', {
    ...more,
    challenge: start.challenge,
    id: c.id,
    client: plain(r.clientDataJSON),
    data: plain(r.authenticatorData),
    signature: plain(r.signature),
    secret: secrets?.secret,
  })
  return { out, secrets }
}

// ---- for the Android app ----

const CURVE = { name: 'ECDH', namedCurve: 'P-256' }

/** What only the two of them can work out. mine is the private key of either, theirs the public key of the other. */
export async function shared(mine: CryptoKey, theirs: Bytes, app: Bytes, page: Bytes) {
  const other = await crypto.subtle.importKey('raw', theirs, CURVE, false, [])
  const secret = await crypto.subtle.deriveBits({ name: 'ECDH', public: other }, mine, 256)
  const key = await hmac(await hmacKey(secret), `dotbook handoff v1\n${toBase64(app)}\n${toBase64(page)}`)
  return crypto.subtle.importKey('raw', key, 'AES-GCM', false, ['encrypt', 'decrypt'])
}

/** Closes the journal's key in a box that only the app can open, because it goes there in a link. */
export async function handOver(app: string, journalKey: Bytes) {
  const mine = (await crypto.subtle.generateKey(CURVE, false, ['deriveBits'])) as CryptoKeyPair
  const page = new Uint8Array(await crypto.subtle.exportKey('raw', mine.publicKey))
  const theirs = fromBase64(app)
  const iv = crypto.getRandomValues(new Uint8Array(12))
  const box = await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv },
    await shared(mine.privateKey, theirs, theirs, page),
    journalKey,
  )
  return toBase64(new Uint8Array([...page, ...iv, ...new Uint8Array(box)]))
}
