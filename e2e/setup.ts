import { chromium, expect, type FullConfig } from '@playwright/test'
import { desktop, open, PASSWORD, phone, synced, USER } from './helpers'
import { PASSWORD as SERVER_PASSWORD, seed } from './seed'

/** Fills the journal the way an app from before there were accounts did, then sets up the account in a browser. */
export default async function setup(config: FullConfig) {
  await seed()
  const { use } = config.projects[0]
  const browser = await chromium.launch(use.launchOptions)
  for (const [name, options] of Object.entries({ phone, desktop })) {
    const { context, page } = await open(browser, { ...options, baseURL: use.baseURL }, '', false)
    await expect(page.getByRole('heading', { name: 'Set up your account' })).toBeVisible()
    await page.screenshot({ path: `shots/${name}-setup.png`, fullPage: true })
    await context.close()
  }
  const { context, page } = await open(
    browser,
    { ...desktop, baseURL: use.baseURL, timezoneId: use.timezoneId, locale: use.locale },
    '',
    false,
  )
  const send = async (server: string, username: string, fresh: string, again: string) => {
    await page.getByLabel('Server password').fill(server)
    await page.getByLabel('Username').fill(username)
    await page.getByLabel('New password', { exact: true }).fill(fresh)
    await page.getByLabel('New password again').fill(again)
    await page.getByRole('button', { name: 'Set up the account' }).click()
  }
  const alert = page.getByRole('alert')
  await send(SERVER_PASSWORD, USER, PASSWORD, 'something else entirely')
  await expect(alert).toHaveText('The two new passwords are not the same.')
  await send(SERVER_PASSWORD, USER, SERVER_PASSWORD, SERVER_PASSWORD)
  await expect(alert).toContainText('Choose another password')
  await send('not the password', USER, PASSWORD, PASSWORD)
  await expect(alert).toHaveText("That is not the server's password.")
  await send(SERVER_PASSWORD, 'no spaces', PASSWORD, PASSWORD)
  await expect(alert).toContainText('for the username')
  await send(SERVER_PASSWORD, USER, PASSWORD, PASSWORD)
  await synced(page)
  await browser.close()
}
