// Every feature by hand, one after the other, in one browser. The rules themselves are tested in web/test/pages.test.ts;
// this checks that the screens follow them. The journal is shared, so each test uses its own words.
import { expect, type Page, test } from '@playwright/test'
import { log, open, phone, row, synced } from './helpers'
import { NOW } from './seed'

test.describe.configure({ mode: 'default' })
let page: Page
test.beforeAll(async ({ browser }) => {
  page = (await open(browser, phone, 'Scenarios')).page
})
test.afterAll(async () => {
  await page.context().close()
})
test.beforeEach(async () => {
  await page.goto('/')
  await synced(page)
})

const tab = (name: string) =>
  page.getByRole('navigation', { name: 'Pages' }).getByRole('link', { name, exact: true }).click()
const inCalendar = (day: number, text: string) =>
  page
    .locator('.calendar > li')
    .nth(day - 1)
    .getByRole('button', { name: text })
const anywhereInCalendar = (text: string) => page.locator('.calendar').getByRole('button', { name: text })
const inList = (text: string) => page.locator('section.page').nth(1).locator('.row', { hasText: text })
const sheet = (name = 'Bullet') => page.getByRole('dialog', { name, exact: true })
const button = (name: string) => page.getByRole('button', { name, exact: true })
const close = () => sheet().getByRole('button', { name: 'Close' }).click()
const undo = () => page.locator('.toast').getByRole('button', { name: 'Undo' }).click()
const section = (name: string) => page.locator('.future > section', { has: page.getByRole('heading', { name }) })
async function goto(url: string) {
  await page.goto(url)
  await synced(page)
}

for (const pen of ['Task', 'Event', 'Note'] as const) {
  test(`month page: a dated ${pen.toLowerCase()} is on its day and nowhere else`, async () => {
    const [later, first] = [`Later ${pen} party`, `First ${pen} party`]
    await tab('Month')
    await log(page, later, pen)
    await expect(inList(later)).toHaveCount(1)
    await expect(anywhereInCalendar(later)).toHaveCount(0)

    // Date it afterwards
    await inList(later).locator('.words').click()
    await sheet().getByLabel('Date', { exact: true }).fill('2027-03-20')
    await expect(sheet()).toContainText('Moves to Sat, Mar 20 when you close this')
    await close()
    await expect(inCalendar(20, later)).toHaveCount(1)
    await expect(anywhereInCalendar(later)).toHaveCount(1)
    await expect(inList(later)).toHaveCount(0)

    // Date it while typing
    await log(page, `${first} Mar 20`, pen)
    await expect(inCalendar(20, first)).toHaveCount(1)
    await expect(inList(first)).toHaveCount(0)

    // Both are on that day's page, and not on today's
    await page.getByRole('link', { name: 'Saturday, March 20' }).click()
    await expect(row(page, later)).toHaveCount(1)
    await expect(row(page, first)).toHaveCount(1)
    await tab('Today')
    await expect(row(page, later)).toHaveCount(0)
    await expect(row(page, first)).toHaveCount(0)

    // Without the date it is back in the list
    await tab('Month')
    await inCalendar(20, later).click()
    await sheet().getByLabel('Date', { exact: true }).fill('')
    await close()
    await expect(inList(later)).toHaveCount(1)
    await expect(anywhereInCalendar(later)).toHaveCount(0)
    await undo()
    await expect(inCalendar(20, later)).toHaveCount(1)
    await expect(inList(later)).toHaveCount(0)
  })
}

test('dating an entry of today: a later day, a later month, and back', async () => {
  await log(page, 'Service the boiler', 'Task')
  await row(page, 'Service the boiler').locator('.words').click()
  await sheet().getByLabel('Date', { exact: true }).fill('2027-03-25')
  await close()
  await expect(row(page, 'Service the boiler')).toContainText('Thu, Mar 25')
  await expect(row(page, 'Service the boiler')).toHaveClass(/gone/)
  await row(page, 'Service the boiler').locator('.words').click()
  await sheet().getByLabel('Date', { exact: true }).fill('2027-05-03')
  await close()
  await expect(row(page, 'Service the boiler')).toContainText('Future log, May 2027')
  await goto('/day/2027-03-25')
  await expect(row(page, 'Service the boiler')).toHaveCount(0)
  await goto('/day/2027-05-03')
  await expect(row(page, 'Service the boiler')).toHaveCount(1)
  await tab('Future')
  await expect(section('May 2027').locator('.row', { hasText: 'Service the boiler' })).toHaveCount(1)
  await goto('/')
  await row(page, 'Service the boiler').locator('.words').click()
  await sheet().getByRole('button', { name: 'Today', exact: true }).click()
  await expect(row(page, 'Service the boiler')).toHaveCount(1)
  await expect(row(page, 'Service the boiler')).not.toHaveClass(/gone/)
})

test('a deadline stays put and shows on its day', async () => {
  await log(page, 'Send the tax forms by Mar 24', 'Task')
  await expect(row(page, 'Send the tax forms')).toContainText('Due Wed, Mar 24')
  await goto('/day/2027-03-24')
  await expect(row(page, 'Send the tax forms')).toHaveCount(1)
  await tab('Month')
  await inCalendar(24, 'Send the tax forms').click()
  await sheet().getByLabel('Deadline').uncheck()
  await expect(sheet()).toContainText('Moves to Wed, Mar 24')
  await close()
  await goto('/')
  await expect(row(page, 'Send the tax forms')).toHaveClass(/gone/)
})

test('typing a year by hand passes through no other year', async () => {
  await log(page, 'Renew the domain', 'Task')
  await row(page, 'Renew the domain').locator('.words').click()
  await sheet().getByLabel('Date', { exact: true }).focus()
  await page.keyboard.type('04152027', { delay: 30 })
  await close()
  await tab('Future')
  await expect(section('April 2027').locator('.row', { hasText: 'Renew the domain' })).toHaveCount(1)
  await goto('/')
  await expect(row(page, 'Renew the domain')).toHaveCount(1)
})

test('edit words, details, kind, star and time', async () => {
  await log(page, 'Cal Ana', 'Task')
  await row(page, 'Cal Ana').locator('.words').click()
  await sheet().getByLabel('Text', { exact: true }).fill('Call Ana')
  await sheet().getByLabel('Details').fill('About the tiles')
  await sheet().getByRole('button', { name: 'Event' }).click()
  await sheet().getByRole('button', { name: 'Star' }).click()
  await sheet().getByLabel('Time').fill('16:15')
  await close()
  await expect(row(page, 'Cal Ana')).toHaveCount(0)
  await expect(row(page, 'Call Ana')).toContainText('4:15 PM')
  await expect(row(page, 'Call Ana')).toContainText('Has details')
  await expect(row(page, 'Call Ana').locator('.star')).toBeVisible()
  await goto('/')
  await expect(row(page, 'Call Ana')).toContainText('4:15 PM')
})

test('drop, pick up, delete and undo', async () => {
  await log(page, 'Try the new cafe', 'Task')
  const it = row(page, 'Try the new cafe')
  await it.locator('.words').click()
  await sheet().getByRole('button', { name: 'Drop' }).click()
  await expect(it).toHaveClass(/dropped/)
  await undo()
  await expect(it).not.toHaveClass(/dropped/)
  await it.locator('.words').click()
  await sheet().getByRole('button', { name: 'Drop' }).click()
  await it.locator('.words').click()
  await sheet().getByRole('button', { name: 'Pick up again' }).click()
  await expect(it).not.toHaveClass(/dropped/)
  await it.locator('.words').click()
  await sheet().getByRole('button', { name: 'Delete' }).click()
  await expect(it).toHaveCount(0)
  await undo()
  await expect(it).toHaveCount(1)
})

test('order and nesting', async () => {
  for (const t of ['Pack list', 'Pack socks', 'Pack maps']) await log(page, t, 'Task')
  const order = () => page.locator('.page').first().locator('.row .text', { hasText: /^Pack/ }).allTextContents()
  await row(page, 'Pack maps').locator('.words').click()
  await sheet().getByRole('button', { name: 'Move up' }).click()
  await close()
  expect(await order()).toEqual(['Pack list', 'Pack maps', 'Pack socks'])
  await row(page, 'Pack maps').locator('.words').click()
  await sheet().getByRole('button', { name: 'Nest under the one above' }).click()
  await close()
  await expect(row(page, 'Pack maps')).toHaveClass(/nested/)
  await row(page, 'Pack list').locator('.words').click()
  await sheet().getByRole('button', { name: 'Tomorrow' }).click()
  await goto('/day/2027-03-11')
  await expect(row(page, 'Pack maps')).toHaveClass(/nested/)
  await expect(row(page, 'Pack socks')).toHaveCount(0)
})

test('habits: add, tick on today and in the month, change, remove', async () => {
  await tab('Month')
  await button('Add a habit').click()
  await sheet('Habit').getByLabel('Name').fill('Stretch')
  await sheet('Habit').getByRole('button', { name: '3', exact: true }).click()
  await sheet('Habit').getByRole('button', { name: 'Save' }).click()
  await page.getByRole('button', { name: 'Stretch, Yesterday' }).click()
  await tab('Today')
  const chip = page.locator('.habits button', { hasText: 'Stretch' })
  await expect(chip).toContainText('1 of 3 this week')
  await chip.click()
  await expect(chip).toContainText('2 of 3 this week')
  await tab('Month')
  await expect(page.getByRole('button', { name: 'Stretch, Today' })).toHaveAttribute('aria-pressed', 'true')
  await button('Stretch').click()
  await sheet('Habit').getByLabel('Name').fill('Stretch well')
  await sheet('Habit').getByRole('button', { name: 'Save' }).click()
  await button('Stretch well').click()
  await sheet('Habit').getByRole('button', { name: 'Remove' }).click()
  await expect(button('Stretch well')).toHaveCount(0)
})

test('collections: add, log, move in and out, rename, put away, search', async () => {
  await tab('Collections')
  await page.getByLabel('New collection').fill('Garden plans')
  await button('Add').click()
  await expect(page.getByRole('heading', { name: 'Garden plans' })).toBeVisible()
  await log(page, 'Order tulip bulbs', 'Task')
  await log(page, 'Prune the apple tree Mar 22', 'Task')
  await expect(row(page, 'Prune the apple tree')).toContainText('Mon, Mar 22')
  await row(page, 'Order tulip bulbs').locator('.words').click()
  await sheet().getByRole('button', { name: 'Today', exact: true }).click()
  await expect(row(page, 'Order tulip bulbs')).toHaveClass(/gone/)
  await tab('Today')
  await row(page, 'Order tulip bulbs').getByRole('button', { name: /Done/ }).click()
  await goto('/day/2027-03-22')
  await expect(row(page, 'Prune the apple tree')).toContainText('Garden plans')
  await tab('Collections')
  await page.locator('.list a', { hasText: 'Garden plans' }).click()
  await expect(row(page, 'Order tulip bulbs')).toHaveClass(/done/)
  await button('Edit').click()
  await sheet('Collection').getByLabel('Name').fill('Garden, spring')
  await sheet('Collection').getByRole('button', { name: 'Save' }).click()
  await button('Edit').click()
  await sheet('Collection').getByRole('button', { name: 'Put away' }).click()
  await tab('Collections')
  await expect(page.getByRole('heading', { name: 'Put away' })).toBeVisible()
  await page.getByLabel('Search').fill('apple prune')
  await expect(page.locator('.row')).toHaveCount(1)
  await expect(page.locator('.row')).toContainText('Garden, spring')
})

test('future log: add to a month and to someday, and move between them', async () => {
  await tab('Future')
  await page.getByRole('button', { name: 'Add to August 2027' }).click()
  const add = page.getByRole('dialog', { name: 'August 2027' })
  await add.getByLabel('New bullet').fill('Book the ferry')
  await add.locator('.pens').getByRole('button', { name: 'Task' }).click()
  await button('Close').click()
  await expect(section('August 2027').locator('.row', { hasText: 'Book the ferry' })).toHaveCount(1)
  await goto('/month/2027-08')
  await expect(inList('Book the ferry')).toHaveCount(1)
  await log(page, 'Island map', 'Note')
  await tab('Future')
  await expect(section('August 2027').locator('.row', { hasText: 'Island map' })).toHaveCount(1)
  await section('August 2027').locator('.row', { hasText: 'Book the ferry' }).locator('.words').click()
  await sheet().getByRole('button', { name: 'Schedule…' }).click()
  await page.getByRole('dialog', { name: 'Schedule' }).getByRole('button', { name: 'Someday' }).click()
  await expect(section('Someday').locator('.row', { hasText: 'Book the ferry' })).toHaveCount(1)
})

test('setting up a month', async () => {
  await goto('/migrate/month')
  await expect(page.locator('.card')).toContainText('Sort the winter clothes')
  await page.getByRole('button', { name: /^March tasks/ }).click()
  await expect(page.locator('.card')).toContainText('Clear out the garage')
  await button('Skip for now').click()
  await expect(page.locator('.sorted')).toContainText('March is set up. One decision made.')
  await tab('Month')
  await expect(inList('Sort the winter clothes')).toHaveCount(1)
})

test('a weekly review', async () => {
  await goto('/review/w/2027-03-01')
  await expect(page.locator('.page')).toContainText('Order the cabinet doors')
  await expect(page.locator('.page')).toContainText('Dinner at Lena and Jo')
  await page.getByLabel('What went well?').fill('The kitchen moved along')
  await button('Finish review').click()
  await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
  await goto('/review/w/2027-03-01')
  await expect(page.getByLabel('What went well?')).toHaveValue('The kitchen moved along')
  await button('Open this review again').click()
  await expect(button('Finish review')).toBeVisible()
})

test('a review on the last day includes that day', async () => {
  await page.clock.setSystemTime(new Date('2027-03-14T20:00:00-04:00'))
  await goto('/')
  await log(page, 'Water the tomatoes', 'Task')
  await goto('/review/w/2027-03-08')
  const card = page.locator('.sorter .card')
  await expect(card).toBeVisible()
  await expect(page.locator('.decide').getByRole('button', { name: 'Today' })).toHaveCount(0)
  // Older ones come first
  while (!(await card.innerText()).includes('Water the tomatoes')) await button('Skip for now').click()
  await page.locator('.decide').getByRole('button', { name: 'Tomorrow' }).click()
  await expect(page.locator('.toast')).toContainText('Moved to tomorrow')
  await expect(page.locator('.sorted')).toContainText('One decision made.')
  await goto('/day/2027-03-15')
  await expect(row(page, 'Water the tomatoes')).toHaveCount(1)
  await page.clock.setSystemTime(NOW)
})

test('the logging box is on every page and follows it', async () => {
  const box = page.getByLabel('New bullet')
  const logs = async (text: string, place: string) => {
    await log(page, text, 'Task')
    await expect(page.locator('.toast')).toContainText(`Task put on ${place}`)
  }
  await tab('Future')
  await logs('Buy seed potatoes', 'Future log, April 2027')
  await expect(section('April 2027').locator('.row', { hasText: 'Buy seed potatoes' })).toHaveCount(1)
  await tab('Collections')
  await logs('Logged from the list', 'Today')
  await tab('Review')
  await logs('Logged from the reviews', 'Today')
  await goto('/review/w/2027-03-08')
  await logs('Call the florist', 'Mon, Mar 15')
  await expect(row(page, 'Call the florist')).toHaveCount(1) // under Look ahead
  await goto('/review/w/2027-03-01')
  await logs('Water the ferns', 'Tomorrow')
  await goto('/review/m/2027-03')
  await logs('Paint the fence', 'April 2027 tasks')
  await goto('/month/2027-04')
  await expect(inList('Paint the fence')).toHaveCount(1)

  // What is typed comes along to the next page, and the settings only hide it.
  await tab('Today')
  await box.fill('Half a thought')
  await tab('Review')
  await expect(page.locator('.reading')).toContainText('Goes to Today')
  await page.locator('.sync').click()
  await expect(box).toBeHidden()
  await tab('Month')
  await expect(box).toHaveValue('Half a thought')
  await page.locator('.pens').getByRole('button', { name: 'Task' }).click()
  await expect(inList('Half a thought')).toHaveCount(1)
})

test('the logging box grows with the text, up to three lines', async () => {
  const box = page.getByLabel('New bullet')
  const height = async () => (await box.boundingBox())!.height
  const heights = [await height()]
  for (const n of [1, 2, 3, 8]) {
    await box.fill('Several words that fill a line. '.repeat(n))
    heights.push(await height())
  }
  const [empty, one, two, three, eight] = heights
  expect(one).toBeGreaterThanOrEqual(empty)
  expect(two).toBeGreaterThan(one)
  expect(three).toBeGreaterThanOrEqual(two)
  expect(eight).toBeLessThan(empty * 2.1)
  expect(await box.evaluate((e) => e.scrollHeight > e.clientHeight)).toBe(true) // the rest scrolls
  await page.screenshot({ path: 'shots/phone-long.png' })
  await box.press('Enter') // logs, and is not a new line
  await expect(box).toHaveValue('')
  expect(await height()).toBe(empty)
})

test('the toast sits right on the logging box', async () => {
  const gap = async (below: string) => {
    const [t, b] = [await page.locator('.toast').boundingBox(), await page.locator(below).boundingBox()]
    return b!.y - t!.y - t!.height
  }
  await goto('/review/w/2027-03-08')
  await button('Finish review').click()
  await expect(page.locator('.toast')).toContainText('Review done')
  expect(await gap('.foot .capture-box')).toBeGreaterThanOrEqual(0)
  expect(await gap('.foot .capture-box')).toBeLessThan(40)
  await page.screenshot({ path: 'shots/phone-toast.png' })
})

test('the calendar: days with entries, further out to a year, and to another day', async () => {
  await button('Calendar').click()
  const picker = page.getByRole('dialog', { name: 'Pick a day' })
  await expect(picker.getByRole('button', { name: 'Saturday, March 6, has entries' })).toHaveClass(/filled/)
  await expect(picker.getByRole('button', { name: 'Sunday, March 7, empty' })).not.toHaveClass(/filled/)
  await expect(picker.getByRole('button', { name: /^Wednesday, March 10, now, open/ })).toHaveClass(/now/)
  await picker.getByRole('button', { name: 'Saturday, March 6, has entries' }).click()
  await expect(picker).toHaveCount(0)
  await expect(page.getByRole('heading', { name: 'Saturday, March 6' })).toBeVisible()
  await expect(row(page, 'Dinner at Lena and Jo')).toHaveCount(1)

  await button('Saturday, March 6').click() // the title does the same
  await picker.getByRole('button', { name: 'March 2027, show the year' }).click()
  await picker.getByRole('button', { name: 'April 2027, has entries' }).click()
  await picker.getByRole('button', { name: 'Thursday, April 22, has entries' }).click()
  await expect(row(page, 'School concert')).toHaveCount(1)
  await button('Calendar').click()
  await page.goBack()
  await expect(picker).toHaveCount(0)
  await expect(page.getByRole('heading', { name: 'Saturday, March 6' })).toBeVisible()
  await button('Calendar').click()
  await picker.getByRole('button', { name: 'Go to today' }).click()
  await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
})

test('all months: a year at a time', async () => {
  await tab('Month')
  await button('All months').click()
  const picker = page.getByRole('dialog', { name: 'Pick a month' })
  await expect(picker.getByRole('button', { name: 'March 2027, now, open, has entries' })).toBeVisible()
  await picker.getByRole('button', { name: 'Next year' }).click()
  await expect(picker.getByRole('heading', { name: '2028' })).toBeVisible()
  await picker.getByRole('button', { name: 'Previous year' }).click()
  await picker.getByRole('button', { name: 'July 2027, has entries' }).click()
  await expect(page.getByRole('heading', { name: 'July 2027' })).toBeVisible()
  await expect(anywhereInCalendar('Lake trip')).toHaveCount(1)
  await page.getByRole('link', { name: 'Back to this month' }).click()
  await expect(page.getByRole('heading', { name: 'March 2027' })).toBeVisible()
})

test('past reviews: a year at a time, then one after the other', async () => {
  await tab('Review')
  await expect(page.getByRole('link', { name: 'Week of February 22, reviewed' })).toHaveClass(/filled/)
  await expect(page.getByRole('link', { name: 'Week of February 15, not reviewed' })).not.toHaveClass(/filled/)
  await expect(page.getByRole('link', { name: 'Week of March 15, not reviewed' })).toHaveCount(0)
  await button('Previous year').click()
  await page.getByRole('link', { name: 'December 2026, reviewed' }).click()
  await expect(page.locator('.wrote')).toContainText('Two weeks with everyone in one house')
  await page.getByRole('link', { name: 'All reviews' }).click()
  await page.getByRole('link', { name: 'Week of February 22, reviewed' }).click()
  await expect(page.locator('.wrote')).toContainText('The cabinets are ordered')
  await page.getByRole('link', { name: 'Next week' }).click()
  await page.getByRole('link', { name: 'Next week' }).click()
  await expect(page.getByRole('heading', { name: 'Week of March 8' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Next week' })).toHaveCount(0)
})

test('the review tab asks only for what is due', async () => {
  await tab('Review')
  const due = page.locator('.nudge', { hasText: 'Last week is ready to look back on' })
  await due.click()
  await expect(page.getByRole('heading', { name: 'Week of March 1' })).toBeVisible()
  await button('Finish review').click()
  await tab('Review')
  await expect(page.getByRole('link', { name: 'Week of March 1, reviewed' })).toBeVisible()
  await expect(due).toHaveCount(0)
})

test('settings: first day of the week, devices, and a copy of everything', async () => {
  await goto('/settings')
  await page.getByLabel('Week starts on').selectOption('Sunday')
  await tab('Month')
  await expect(page.locator('.calendar > li').nth(6)).toHaveClass(/week/) // March 7 is a Sunday
  await goto('/settings')
  await page.getByLabel('Week starts on').selectOption('Monday')
  await expect(page.locator('.devices')).toContainText('This device')
  const file = page.waitForEvent('download')
  await button('Download everything').click()
  expect((await file).suggestedFilename()).toBe('dotbook-2027-03-10.json')
})

test('settings: how this browser looks, and how times read', async () => {
  const root = page.locator('html')
  const back = () => page.evaluate(() => getComputedStyle(document.body).backgroundColor)
  await goto('/settings')
  const light = await back()
  await button('Dark').click()
  expect(await back()).not.toBe(light)
  await button('Large').click()
  await button('Compact').click()
  await button('Plain').click()
  await button('15:30').click()
  await goto('/') // kept, and there from the first moment
  for (const [key, value] of [
    ['theme', 'dark'],
    ['size', 'large'],
    ['paper', 'plain'],
    ['rows', 'compact'],
  ])
    await expect(root).toHaveAttribute(`data-${key}`, value)
  await expect(row(page, 'Standup')).toContainText('09:30')
  await goto('/settings')
  for (const name of ['Auto', 'Normal', 'Comfortable', 'Dots', '3:30 PM']) await button(name).click()
  expect(await back()).toBe(light)
  await goto('/')
  await expect(root).not.toHaveAttribute('data-theme')
  await expect(row(page, 'Standup')).toContainText('9:30 AM')
})

test('titles have room beside the buttons on small phones', async () => {
  const size = page.viewportSize()!
  for (const width of [320, 360, 390]) {
    await page.setViewportSize({ width, height: 740 })
    for (const url of ['/', '/day/2027-09-29', '/month/2027-09', '/review/w/2027-02-22', '/review/m/2027-02']) {
      await page.goto(url)
      const title = page.locator('h1')
      await expect(title).toBeVisible()
      expect(await title.evaluate((h) => h.scrollWidth - h.clientWidth), `${url} at ${width}`).toBeLessThanOrEqual(0)
      for (const icon of await page.locator('header .icon:is(a, button)').all())
        expect((await icon.boundingBox())!.width).toBeGreaterThanOrEqual(44)
    }
  }
  await page.setViewportSize(size)
})

test('the pens come out when writing starts', async () => {
  const pens = page.locator('.foot .pens')
  await expect(pens).toBeHidden()
  await page.getByLabel('New bullet').focus()
  await expect(pens).toBeVisible()
  await page.getByLabel('New bullet').blur()
  await expect(pens).toBeHidden()
  await page.getByLabel('New bullet').fill('Half a thought')
  await page.getByLabel('New bullet').blur()
  await expect(pens).toBeVisible()
  await page.getByLabel('New bullet').fill('')
})

/** One finger across the middle of the page. */
async function swipe(dx: number, dy = 0, x = 200, y = 400) {
  const cdp = await page.context().newCDPSession(page)
  const touch = (type: string, points: object[]) =>
    cdp.send('Input.dispatchTouchEvent' as never, { type, touchPoints: points } as never)
  await touch('touchStart', [{ x, y }])
  for (let i = 1; i <= 8; i++) await touch('touchMove', [{ x: x + (dx * i) / 8, y: y + (dy * i) / 8 }])
  await touch('touchEnd', [])
  await cdp.detach()
}

test('swiping turns the days', async () => {
  const day = (name: string) => expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
  await swipe(-150)
  await day('Thursday, March 11')
  await swipe(-150)
  await day('Friday, March 12')
  await swipe(150)
  await day('Thursday, March 11')
  await swipe(150)
  await day('Wednesday, March 10')
  await expect(page).toHaveURL(/\/$/)
  await swipe(-20) // not far enough
  await swipe(-20, 200) // up and down scrolls
  await swipe(-150, 0, 380) // from the edge, which is the browser's
  await page.waitForTimeout(400)
  await day('Wednesday, March 10')
  await expect(page.locator('dialog')).toHaveCount(0) // and nothing under the finger was pressed
  expect(await page.locator('.turns').evaluate((e) => getComputedStyle(e).transform)).toBe('none')
})

test('quick swipes all count, whatever the time between them', async () => {
  const day = (name: string) => expect(page.getByRole('heading', { name, exact: true })).toBeVisible()
  for (const gap of [0, 40, 80, 120, 160, 240]) {
    for (const [dx, name] of [
      [-150, 'Sunday, March 14'],
      [150, 'Wednesday, March 10'],
    ] as const) {
      for (let i = 0; i < 4; i++) {
        await swipe(dx)
        await new Promise((done) => setTimeout(done, gap))
      }
      await day(name)
    }
  }
})

test('the month opens at today, and Back finds it as it was left', async () => {
  await page.clock.setFixedTime(new Date('2027-03-26T14:30:00Z'))
  const date = (name: string) => page.getByRole('link', { name, exact: true })
  try {
    await goto('/')
    await tab('Month')
    await expect(date('Friday, March 26')).toBeInViewport()
    await expect(date('Monday, March 1')).not.toBeInViewport()
    for (const name of ['Previous month', 'All months']) await expect(page.getByLabel(name)).toBeInViewport()
    await expect(page.getByRole('button', { name: /^Settings/ })).toBeInViewport()
    await page.getByLabel('Previous month').click()
    await expect(date('Monday, February 1')).toBeInViewport()
    await page.getByRole('link', { name: 'Back to this month' }).click()
    await expect(date('Friday, March 26')).toBeInViewport()
    await page.evaluate(() => scrollTo(0, 0))
    await date('Tuesday, March 2').click()
    await page.goBack()
    await expect(date('Tuesday, March 2')).toBeInViewport()
  } finally {
    await page.clock.setFixedTime(new Date('2027-03-10T14:30:00Z'))
  }
})

test('settings are one press away on every tab, and losing the server moves nothing', async () => {
  for (const url of ['/', '/month', '/future', '/collections', '/review']) {
    await goto(url)
    await expect(page.getByRole('button', { name: 'Settings. Synced' })).toBeVisible()
  }
  const top = () => page.locator('h1').first().boundingBox()
  const before = await top()
  await page.context().setOffline(true)
  await page.evaluate(() => dispatchEvent(new Event('online'))) // asks for a sync at once
  await expect(page.getByRole('button', { name: 'Settings. Offline' })).toBeVisible({ timeout: 15000 })
  expect(await top()).toEqual(before)
  await page.getByRole('button', { name: /^Settings/ }).click()
  await expect(page.getByRole('heading', { name: 'Settings' })).toBeVisible()
  const sync = page.locator('.panel').first()
  await expect(sync).toContainText('No changes waiting')
  await expect(sync).toContainText('The server is out of reach')
  await button('15:30').click()
  await expect(sync).toContainText('1 change waiting')
  await expect(sync).toContainText('Last synced')
  await page.screenshot({ path: 'shots/phone-waiting.png' })
  await page.context().setOffline(false)
  await button('Sync now').click()
  await expect(sync).toContainText('Up to date')
  await expect(sync).not.toContainText('waiting')
  await button('3:30 PM').click()
  await expect(sync).toContainText('Up to date')
})

test('the keyboard', async () => {
  await page.locator('body').press('n')
  await page.keyboard.type('Typed without a mouse')
  await page.keyboard.press('Control+2')
  await expect(row(page, 'Typed without a mouse').getByRole('button', { name: /Done/ })).toHaveCount(0) // an event
  await page.keyboard.press('Escape')
  await page.keyboard.press('f')
  await expect(page.getByRole('heading', { name: 'Future log' })).toBeVisible()
  await page.keyboard.press('/')
  await page.keyboard.type('without a mouse')
  await expect(page.locator('.row')).toHaveCount(1)
})

test('what is logged survives closing the page in the same moment, without a server', async () => {
  await page.context().setOffline(true)
  for (let n = 1; n <= 8; n++) {
    await log(page, `Logged and closed ${n}`, 'Note')
    await page.reload()
  }
  await expect(page.locator('.row', { hasText: 'Logged and closed' })).toHaveCount(8)
  await page.context().setOffline(false)
  await synced(page)
})

// Last, because the clock doesn't go back.
test('at midnight today becomes yesterday, and its open tasks ask to be migrated', async () => {
  await log(page, 'Left over at midnight', 'Task')
  await page.clock.setSystemTime(new Date('2027-03-11T14:30:00Z'))
  await page.clock.runFor(31000)
  await expect(page.getByRole('heading', { name: 'Thursday, March 11' })).toBeVisible()
  await expect(row(page, 'Left over at midnight')).toHaveCount(0)
  await expect(page.locator('.nudge')).toContainText('from earlier days')
})
