import { expect, test } from 'vitest'
import spec from '../../spec/handoff.json'
import { handOver, shared } from '../src/core/passkey'
import { type Bytes, fromBase64, hex } from '../src/core/seal'

/** What the Android app does with a box. */
async function take(box: string) {
  const all: Bytes = fromBase64(box)
  const mine = await crypto.subtle.importKey(
    'pkcs8',
    fromBase64(spec.app.private),
    { name: 'ECDH', namedCurve: 'P-256' },
    false,
    ['deriveBits'],
  )
  const page = all.slice(0, 65)
  const key = await shared(mine, page, fromBase64(spec.app.public), page)
  const iv = all.slice(65, 77)
  return hex(new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv }, key, all.slice(77))))
}

test("the journal's key reaches the app, and only the app", async () => {
  expect(await take(spec.box)).toBe(spec.key)
  for (const r of spec.refused) await expect(take(r.box), r.why).rejects.toThrow()
  const key = Uint8Array.from(spec.key.match(/../g) ?? [], (x) => parseInt(x, 16))
  const box = await handOver(spec.app.public, key)
  expect(await take(box)).toBe(spec.key)
  expect(await handOver(spec.app.public, key)).not.toBe(box)
})
