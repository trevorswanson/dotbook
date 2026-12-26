import { expect, type Page, test } from '@playwright/test'
import { desktop, fillSignIn, PASSWORD, phone, synced } from './helpers'
import { NOW } from './seed'

/** Everything on the page that is not between or on the dots, in words. */
const offGrid = (page: Page) =>
  page.evaluate(() => {
    const grid = Number.parseFloat(getComputedStyle(document.body).lineHeight)
    const dot = getComputedStyle(document.body).backgroundPosition.split(' ').map(Number.parseFloat)
    /** How far from the nearest row or column of dots. */
    const off = (at: number, axis: 0 | 1) => {
      const n = (at - dot[axis] - grid / 2) / grid
      return Math.abs(n - Math.round(n)) * grid
    }
    const out: string[] = []
    const BOXES =
      '.panel, .card, .wrote, .nudge, button:not(.link, .zoom, .words, .bullet, .icon, .card-text, .panel button, .on-day button, .grid button), input, textarea'
    const name = (e: Element) => `${e.tagName}.${e.className} "${e.textContent?.trim().slice(0, 30)}"`
    const page = document.querySelector('main')!
    for (const e of page.querySelectorAll(BOXES)) {
      const r = e.getBoundingClientRect()
      if (!r.width) continue
      const wrong = [off(r.left, 0), off(r.top + scrollY, 1), off(r.right, 0), off(r.bottom + scrollY, 1)]
      if (wrong.some((n) => n > 0.6)) out.push(`${name(e)} ${wrong.map((n) => n.toFixed(1))}`)
    }
    const words = document.createTreeWalker(page, NodeFilter.SHOW_TEXT)
    while (words.nextNode()) {
      const e = words.currentNode.parentElement!
      if (!words.currentNode.textContent?.trim() || e.closest(`${BOXES}, .cell, .step span`)) continue
      const range = document.createRange()
      range.selectNodeContents(words.currentNode)
      const tall = Number.parseFloat(getComputedStyle(e).lineHeight) > grid
      for (const r of range.getClientRects()) {
        const middle = off(r.top + r.height / 2 + scrollY + (tall ? 0 : grid / 2), 1)
        if (middle > 2) out.push(`${name(e)} text ${middle.toFixed(1)}`)
      }
    }
    return out
  })

test('everything on the page lines up with the dots', async ({ browser }) => {
  test.setTimeout(180000)
  const small = { ...phone, viewport: { width: 360, height: 740 } }
  const tablet = { ...phone, viewport: { width: 900, height: 1100 } }
  for (const [name, options, look] of [
    ['phone', phone, {}],
    ['small phone, large text', small, { size: 'large' }],
    ['phone, small text', phone, { size: 'small' }],
    ['tablet', tablet, {}],
    ['desktop', desktop, {}],
    ['desktop, large text', desktop, { size: 'large' }],
    ['phone, compact', phone, { rows: 'compact' }],
    ['small phone, compact, large text', small, { rows: 'compact', size: 'large' }],
    ['desktop, compact', desktop, { rows: 'compact' }],
  ] as const) {
    const context = await browser.newContext(options)
    const page = await context.newPage()
    await page.clock.install({ time: NOW })
    await page.goto('/')
    await page.evaluate((l) => localStorage.setItem('dotbook-look', JSON.stringify(l)), look)
    await fillSignIn(page, PASSWORD, 'grid')
    await synced(page)
    for (const url of [
      '/',
      '/month',
      '/future',
      '/collections',
      '/c/kitchen',
      '/review',
      '/review/w/2027-02-22',
      '/review/m/2027-02',
      '/migrate',
      '/settings',
    ]) {
      await page.goto(url)
      await synced(page)
      await page.evaluate(() => document.fonts.ready.then(() => scrollTo(0, 0)))
      expect.soft(await offGrid(page), `${name} ${url}`).toEqual([])
      if (name === 'phone, compact' || name === 'desktop, compact')
        await page.screenshot({
          path: `shots/${name.replace(', ', '-')}${url.replaceAll('/', '-')}.png`,
          fullPage: true,
        })
    }
    await context.close()
  }
})
