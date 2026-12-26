// Turns a password into the secret that signs in, and into the key that unlocks an encrypted journal. The server only
// ever sees the first. spec/secret.json has cases
// that the Android app must get the same answers for.

/** How to do it, as the server keeps it for each account. */
export interface Kdf {
  alg: string
  m: number
  t: number
  p: number
  salt: string
}

const hex = (b: Uint8Array) => Array.from(b, (x) => x.toString(16).padStart(2, '0')).join('')
const bytes = (s: string) => Uint8Array.from(s.match(/../g) ?? [], (x) => parseInt(x, 16))

/** For a new password. */
export const newKdf = (): Kdf => ({
  alg: 'argon2id',
  m: 65536,
  t: 3,
  p: 1,
  salt: hex(crypto.getRandomValues(new Uint8Array(16))),
})

/** A server that asks for less may want a secret that is easy to guess the password from. */
const safe = (k: Kdf) =>
  k.alg === 'argon2id' &&
  k.m >= 19456 &&
  k.m <= 262144 &&
  k.t >= 2 &&
  k.t <= 20 &&
  k.p >= 1 &&
  k.p <= 4 &&
  /^([0-9a-f]{2}){16,64}$/.test(k.salt)

export interface Secrets {
  /** Shows the server that this is the right password. */
  secret: string
  /** Opens the locked copy of the journal's key. It stays here, and can't be worked out from the secret. */
  unlock: Uint8Array<ArrayBuffer>
}

export const signInSecret = async (password: string, kdf: Kdf) => (await fromPassword(password, kdf)).secret

export async function fromPassword(password: string, kdf: Kdf): Promise<Secrets> {
  if (!safe(kdf)) throw new Error('unsafe_kdf')
  const { argon2id, createHMAC, createSHA256 } = await import('hash-wasm')
  const master = await argon2id({
    password: password.normalize('NFKC'),
    salt: bytes(kdf.salt),
    memorySize: kdf.m,
    iterations: kdf.t,
    parallelism: kdf.p,
    hashLength: 32,
    outputType: 'binary',
  })
  const h = await createHMAC(createSHA256(), master)
  return {
    secret: h.init().update('dotbook sign-in v1').digest('hex'),
    unlock: new Uint8Array(h.init().update('dotbook unlock v1').digest('binary')),
  }
}
