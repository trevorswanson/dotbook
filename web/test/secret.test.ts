import { expect, it } from 'vitest'
import spec from '../../spec/secret.json'
import { newKdf, signInSecret } from '../src/core/secret'

for (const c of spec.cases) it(c.password, async () => expect(await signInSecret(c.password, c.kdf)).toBe(c.secret))
for (const kdf of spec.refused)
  it('refuses ' + JSON.stringify(kdf), () => expect(signInSecret('x', kdf)).rejects.toThrow('unsafe_kdf'))
it('makes settings it accepts, with a new salt each time', async () => {
  expect(newKdf().salt).not.toBe(newKdf().salt)
  expect(await signInSecret('a password', newKdf())).toMatch(/^[0-9a-f]{64}$/)
})
