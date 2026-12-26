import { expect, it } from 'vitest'
import spec from '../../spec/accounts.json'
import { mayTakeOver } from '../src/core/account'

it.each(spec.cases)('$had may become $to: $ok', ({ had, to, ok }) => {
  expect(mayTakeOver(had, to)).toBe(ok)
})
