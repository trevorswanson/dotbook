import { expect, it } from 'vitest'
import { mayTakeOver } from '../src/core/account'
import spec from '../../spec/accounts.json'

it.each(spec.cases)('$had may become $to: $ok', ({ had, to, ok }) => { expect(mayTakeOver(had, to)).toBe(ok) })
