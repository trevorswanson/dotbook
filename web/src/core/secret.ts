// Turns a password into the secret that signs in. The server only ever sees the secret. spec/secret.json has cases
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

export async function signInSecret(password: string, kdf: Kdf): Promise<string> {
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
  // The master stays here. Encrypting the journal will take another secret from it, which can't be worked out from this one.
  const h = await createHMAC(createSHA256(), master)
  return h.init().update('dotbook sign-in v1').digest('hex')
}
