import { describe, expect, it } from 'vitest'
import { capture, place, reviewTarget } from '../src/core/capture'
import captures from '../../spec/capture.json'
import places from '../../spec/place.json'

describe('capture', () => {
  for (const c of captures.cases) it(c.in, () => expect(capture(c.in, captures.today)).toEqual(c.out))
  it('leaves dates alone when asked', () =>
    expect(capture('Email Bob Jan 14', '2026-12-25', false)).toEqual({ text: 'Email Bob Jan 14' }))
})
describe('place', () => {
  for (const c of places.cases) {
    it(`${c.from} ${JSON.stringify(c.in)} keep=${c.keep}`, () =>
      expect(place(c.in, c.from, places.today, c.keep)).toEqual(c.out))
  }
  for (const c of places.reviews) it(`reviewing ${c.id}`, () => expect(reviewTarget(c.id, places.today)).toBe(c.out))
})
