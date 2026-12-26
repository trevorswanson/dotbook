import { expect, it } from 'vitest'
import spec from '../../spec/lock.json'
import { cleanCode, fromCode, hold, lock, Mistyped, newRecoveryCode, openLock, WrongLock } from '../src/core/lock'
import { fromPassword } from '../src/core/secret'

const key = Uint8Array.from(spec.key.match(/../g)!, (x) => parseInt(x, 16))

it('opens a lock with the password', async () => {
  const { unlock } = await fromPassword(spec.password.password, spec.password.kdf)
  expect(await openLock(unlock, 'password', spec.password.lock)).toEqual(key)
  expect(await openLock(unlock, 'password', await lock(unlock, 'password', key))).toEqual(key)
  for (const c of spec.refused) await expect(openLock(unlock, 'password', c.lock), c.why).rejects.toThrow(WrongLock)
})
for (const typed of spec.recovery.typed)
  it('opens a lock with the code ' + typed, async () => {
    const { secret, unlock } = await fromCode(typed)
    expect(secret).toBe(spec.recovery.secret)
    expect(await openLock(unlock, 'recovery', spec.recovery.lock)).toEqual(key)
  })
for (const typed of spec.mistyped)
  it(`sees that "${typed}" is mistyped`, () => expect(fromCode(typed)).rejects.toThrow(Mistyped))
it('proves that it has the key', async () => expect((await hold(key)).proof).toBe(spec.proof))
it('makes codes that it can read', async () => {
  const code = newRecoveryCode()
  expect(code).toMatch(/^([0-9A-HJKMNP-TV-Z]{4}-){6}[0-9A-HJKMNP-TV-Z]{4}$/)
  expect(code).not.toBe(newRecoveryCode())
  expect(cleanCode(code)).toHaveLength(28)
  await fromCode(code)
})
