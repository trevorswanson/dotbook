import { describe, expect, it } from 'vitest'
import spec from '../../spec/seal.json'
import { fieldCode, keysFrom, newJournalKey, openRecord, recordCode, sealChange, Unreadable } from '../src/core/seal'
import type { Pending, Rec } from '../src/core/store'

const bytes = (hex: string) => Uint8Array.from(hex.match(/../g)!, (x) => parseInt(x, 16))
const keys = await keysFrom(bytes(spec.key))
const pendingOf = (r: Rec): Pending => ({
  id: r.id,
  type: r.type,
  f: Object.fromEntries(Object.entries(r.f).map(([k, [v, ts]]) => [k, { v, ts, base: '*' }])),
})
const recOf = (p: Pending): Rec => ({
  id: p.id,
  type: p.type,
  f: Object.fromEntries(Object.entries(p.f).map(([k, c]) => [k, [c.v, c.ts]])),
})

describe('an encrypted journal', () => {
  for (const c of spec.cases as unknown as { why?: string; plain: Rec; wire: Rec }[]) {
    it(c.why ?? c.plain.id, async () => {
      expect(await openRecord(keys, c.wire)).toEqual(c.plain)
      if (c.plain.type === 'conflict') return
      expect(await recordCode(keys, c.plain.id)).toBe(c.wire.id)
      const codes = await Promise.all(Object.keys(c.plain.f).map((k) => fieldCode(keys, c.plain.id, k)))
      expect(codes).toEqual(Object.keys(c.wire.f))
      const sealed = await sealChange(keys, pendingOf(c.plain))
      expect(await openRecord(keys, recOf(sealed))).toEqual(c.plain)
      for (const [k, [v]] of Object.entries(c.wire.f)) expect(sealed.f[k].v).toHaveLength((v as string).length)
    })
  }
  for (const c of spec.refused as unknown as { why: string; wire: Rec }[])
    it('refuses what was ' + c.why, () => expect(openRecord(keys, c.wire)).rejects.toThrow(Unreadable))

  it('says nothing twice the same way, and nothing to another key', async () => {
    const p: Pending = { id: 'i1', type: 'item', f: { text: { v: 'Hi', ts: '1', base: '' } } }
    const [a, b] = [await sealChange(keys, p), await sealChange(keys, p)]
    expect(Object.values(a.f)[0].v).not.toBe(Object.values(b.f)[0].v)
    expect(JSON.stringify(a)).not.toContain('item')
    await expect(openRecord(await keysFrom(newJournalKey()), recOf(a))).rejects.toThrow(Unreadable)
  })
})
