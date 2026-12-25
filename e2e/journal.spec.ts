// The container, driven through real browsers. Every test reads and writes the same journal, so each uses its own words.
import AxeBuilder from '@axe-core/playwright'
import { expect, test, type Browser, type BrowserContext, type Page } from '@playwright/test'
import { NOW, PASSWORD, seed } from './seed'

const phone = { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true }
const desktop = { viewport: { width: 1440, height: 900 } }

async function open(browser: Browser, options: object, device: string, signIn = true): Promise<{ context: BrowserContext; page: Page }> {
  const context = await browser.newContext(options)
  const page = await context.newPage()
  await page.clock.install({ time: NOW })
  page.on('pageerror', (e) => { throw e })
  await page.goto('/')
  if (signIn) {
    await page.getByLabel('Password').fill(PASSWORD)
    await page.getByLabel('Name this device').fill(device)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
    await synced(page)
  }
  return { context, page }
}
const synced = (page: Page) => expect(page.locator('.sync.synced')).toBeVisible({ timeout: 15000 })
const row = (page: Page, text: string) => page.locator('.page').first().locator('.row', { hasText: text })
async function log(page: Page, text: string, pen: 'Task' | 'Event' | 'Note') {
  await page.getByLabel('New bullet').fill(text)
  await page.locator('.pens').getByRole('button', { name: pen }).click()
}

test.beforeAll(async () => { await seed() })

test('log a task, an event and a note, and send a date to the future log', async ({ browser }) => {
  const { context, page } = await open(browser, phone, 'Phone')
  await log(page, 'Order the paint', 'Task')
  await log(page, 'Neighbors came by', 'Event')
  await log(page, 'Paint code is NCS 2050', 'Note')
  await page.getByLabel('New bullet').fill('Passport photo May 4 2pm')
  await expect(page.locator('.reading')).toContainText('Tue, May 4, 2 PM')
  await expect(page.locator('.reading')).toContainText('Goes to Future log, May 2027')
  await page.keyboard.press('Enter')
  await expect(row(page, 'Passport photo')).toContainText('Future log, May 2027')
  await page.getByLabel('New bullet').fill('Ask Ana about the May 20 offsite')
  await page.getByRole('button', { name: 'Not a date' }).click()
  await page.keyboard.press('Enter')
  await expect(row(page, 'Ask Ana about the May 20 offsite')).toBeVisible()
  await row(page, 'Order the paint').getByRole('button', { name: /Done/ }).click()
  await expect(row(page, 'Order the paint')).toHaveClass(/done/)
  await page.getByRole('link', { name: 'Future' }).click()
  await expect(page.locator('section', { has: page.getByRole('heading', { name: 'May 2027' }) }).last()).toContainText('Passport photo')
  await context.close()
})

test('two browsers go offline, change the same task, and agree afterwards', async ({ browser }) => {
  const a = await open(browser, phone, 'Offline phone')
  const b = await open(browser, desktop, 'Offline laptop')
  await log(a.page, 'Fix the dripping tap', 'Task')
  await log(a.page, 'Write to the landlord', 'Task')
  await synced(a.page)
  await expect(row(b.page, 'Fix the dripping tap')).toBeVisible() // arrives by itself

  await a.context.setOffline(true)
  await b.context.setOffline(true)
  await row(a.page, 'Fix the dripping tap').getByRole('button', { name: /Done/ }).click()
  await row(a.page, 'Write to the landlord').locator('.words').click()
  await a.page.getByLabel('Text', { exact: true }).fill('Write to the landlord about heating')
  await a.page.getByRole('button', { name: 'Close' }).click()
  await log(a.page, 'Only on the phone', 'Note')

  await row(b.page, 'Fix the dripping tap').locator('.words').click()
  await b.page.getByRole('button', { name: 'Tomorrow' }).click()
  await row(b.page, 'Write to the landlord').locator('.words').click()
  await b.page.getByLabel('Text', { exact: true }).fill('Call the landlord')
  await b.page.getByRole('button', { name: 'Close' }).click()
  await log(b.page, 'Only on the laptop', 'Note')

  // The app itself opens without a network, with everything in it.
  await a.page.reload()
  await expect(row(a.page, 'Only on the phone')).toBeVisible()

  await a.context.setOffline(false)
  await b.context.setOffline(false)
  for (const { page } of [a, b]) {
    await expect(row(page, 'Only on the phone')).toBeVisible({ timeout: 30000 })
    await expect(row(page, 'Only on the laptop')).toBeVisible({ timeout: 30000 })
    await expect(row(page, 'Fix the dripping tap')).toHaveCount(1)
    await expect(row(page, 'Fix the dripping tap')).toHaveClass(/gone/)
    await expect(row(page, 'the landlord')).toHaveCount(1)
    await expect(row(page, 'the landlord')).toContainText('Two versions')
  }
  await a.page.goto('/day/2027-03-11')
  await expect(row(a.page, 'Fix the dripping tap')).toHaveClass(/done/)
  await a.context.close()
  await b.context.close()
})

test('migrate earlier days with the keyboard', async ({ browser }) => {
  const { context, page } = await open(browser, desktop, 'Laptop')
  await page.getByRole('link', { name: /open tasks from earlier days/ }).click()
  await expect(page.locator('.card')).toContainText('Compare boiler quotes')
  await expect(page.locator('.card')).toContainText('Moved 3 times')
  await page.keyboard.press('t')
  await expect(page.locator('.card')).toContainText('Send Dana the agenda')
  await page.keyboard.press('d')
  await expect(page.locator('.card')).toContainText('Book the campsite')
  await page.keyboard.press('z')
  await expect(page.locator('.card')).toContainText('Send Dana the agenda')
  await page.keyboard.press('d')
  await page.keyboard.press('s')
  await page.getByRole('button', { name: 'June 2027' }).click()
  await page.keyboard.press('x')
  await expect(page.locator('.sorted')).toContainText('Earlier days are settled')
  await page.getByRole('link', { name: 'Go to today' }).click()
  await expect(row(page, 'Compare boiler quotes')).toBeVisible()
  await page.goto('/day/2027-03-08')
  await expect(row(page, 'Compare boiler quotes')).toHaveClass(/gone/)
  await page.goto('/day/2027-03-09')
  await expect(row(page, 'Send Dana the agenda')).toHaveClass(/dropped/)
  await context.close()
})

test('pictures and accessibility', async ({ browser }) => {
  test.setTimeout(120000)
  for (const [name, options] of Object.entries({
    'phone': phone, 'phone-dark': { ...phone, colorScheme: 'dark' }, 'desktop': desktop, 'desktop-dark': { ...desktop, colorScheme: 'dark' },
  })) {
    const first = await open(browser, options, name, false)
    await first.page.screenshot({ path: `shots/${name}-signin.png` })
    await first.context.close()
    const { context, page } = await open(browser, options, name)
    const shot = async (what: string, full = false) => {
      await page.evaluate(() => document.fonts.ready)
      await page.screenshot({ path: `shots/${name}-${what}.png`, fullPage: full })
      const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa'])
        .disableRules(['target-size']).analyze() // it counts what the pinned capture bar happens to cover
      expect.soft(violations.map((v) => `${name} ${what}: ${v.id} ${v.nodes[0].html}`)).toEqual([])
      if (!what.endsWith('grid')) expect.soft(await page.evaluate(() => document.documentElement.scrollWidth - innerWidth), `${name} ${what} scrolls sideways`).toBeLessThanOrEqual(0)
    }
    await shot('today')
    await page.getByLabel('New bullet').fill('Dentist April 14 3pm')
    await shot('capture')
    await page.getByLabel('New bullet').fill('')
    await row(page, 'Call the plumber').locator('.words').click()
    await shot('bullet')
    await page.keyboard.press('Escape')
    for (const [what, url] of Object.entries({ month: '/month', future: '/future', collections: '/collections', collection: '/c/kitchen', review: '/review', week: '/review/w/2027-03-01', monthsetup: '/review/m/2027-02', settings: '/settings', migrate: '/migrate/month' })) {
      await page.goto(url)
      await synced(page)
      await shot(what, true)
    }
    await context.close()
  }
})
