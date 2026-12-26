import { execSync } from 'node:child_process'
import { expect, test } from '@playwright/test'
import { desktop, fillSignIn, log, open, PASSWORD, phone, row, synced, USER } from './helpers'

test('a wrong password, and then the right one', async ({ browser }) => {
  const { context, page } = await open(browser, phone, 'Phone', false)
  await fillSignIn(page, 'not my password', 'Phone')
  await expect(page.getByRole('alert')).toHaveText('That username or password is not right.')
  await fillSignIn(page, PASSWORD, 'Phone')
  await synced(page)
  await context.close()
})

test('change the password, and sign in again where that ended the sign-in', async ({ browser }) => {
  const laptop = await open(browser, desktop, 'Laptop')
  const tablet = await open(browser, phone, 'Tablet')
  const change = async (from: string, to: string) => {
    await laptop.page.goto('/settings')
    await expect(laptop.page.getByText(`Signed in as ${USER}.`)).toBeVisible()
    await laptop.page.getByRole('button', { name: 'Change password' }).click()
    const sheet = laptop.page.getByRole('dialog')
    await sheet.getByLabel('Current password').fill(from)
    await sheet.getByLabel('New password', { exact: true }).fill(to)
    await sheet.getByLabel('New password again').fill(to)
    await sheet.getByRole('button', { name: 'Change password' }).click()
  }
  await change('not my password', 'a second password')
  await expect(laptop.page.getByRole('alert')).toHaveText('Your current password is not right.')
  await laptop.page.screenshot({ path: 'shots/desktop-password.png' })
  await laptop.page.keyboard.press('Escape')
  await change(PASSWORD, 'a second password')
  await expect(laptop.page.getByText('your other devices were signed out')).toBeVisible()
  await expect(laptop.page.locator('.devices li')).toHaveCount(1)

  // The other device keeps what it writes meanwhile, and sends it after signing in.
  await log(tablet.page, 'Written while signed out', 'Note')
  await tablet.page.getByRole('button', { name: 'Sign in again', exact: true }).click()
  const again = tablet.page.getByRole('dialog')
  await expect(again.getByLabel('Username')).toHaveValue(USER)
  await tablet.page.screenshot({ path: 'shots/phone-again.png' })
  await again.getByLabel('Password').fill('a second password')
  await again.getByRole('button', { name: 'Sign in', exact: true }).click()
  await synced(tablet.page)
  await laptop.page.goto('/')
  await expect(row(laptop.page, 'Written while signed out')).toBeVisible()
  await change('a second password', PASSWORD)
  await expect(laptop.page.getByText('your other devices were signed out')).toBeVisible()
  await laptop.context.close()
  await tablet.context.close()
})

test('a forgotten password', async ({ browser }) => {
  const link = () =>
    execSync(`${process.env.DOTBOOK_RESET ?? 'docker exec dotbook /dotbook reset'} ${USER}`)
      .toString()
      .match(/\/reset#\w+/)![0]
  const { context, page } = await open(browser, phone, 'Phone', false)
  const used = link()
  await page.goto(used)
  await expect(page.getByLabel('Username')).toHaveValue(USER)
  await page.screenshot({ path: 'shots/phone-reset.png', fullPage: true })
  await page.getByLabel('New password', { exact: true }).fill(PASSWORD)
  await page.getByLabel('New password again').fill(PASSWORD)
  await page.getByRole('button', { name: 'Save the password' }).click()
  await synced(page)
  await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
  await context.close()
  const second = await open(browser, phone, 'Phone', false)
  await second.page.goto(used)
  await second.page.reload() // only what follows the # changed, which doesn't load the page again
  await expect(second.page.getByRole('alert')).toContainText('This link has been used')
  await second.context.close()
})

test("another account's sign-in can't take over the journal that is here", async ({ browser }) => {
  const { context, page } = await open(browser, desktop, 'Laptop')
  await page.evaluate(() =>
    localStorage.setItem('dotbook-account', JSON.stringify({ id: 'someone', username: 'dana', admin: false })),
  )
  await context.clearCookies()
  await page.goto('/')
  await page.getByRole('button', { name: 'Sign in again', exact: true }).click()
  const again = page.getByRole('dialog')
  await expect(again.getByLabel('Username')).toHaveValue('dana')
  await again.getByLabel('Username').evaluate((e: HTMLInputElement) => {
    e.value = 'robin'
  })
  await again.getByLabel('Password').fill(PASSWORD)
  await again.getByRole('button', { name: 'Sign in', exact: true }).click()
  await expect(page.getByRole('alert')).toContainText('This browser has the journal of dana')
  await context.close()
})
