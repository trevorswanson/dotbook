import { type Browser, type BrowserContext, expect, type Page } from '@playwright/test'
import { NOW } from './seed'

export const USER = 'robin'
export const PASSWORD = 'my own long password'

export const phone = { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true }
export const desktop = { viewport: { width: 1440, height: 900 } }

export async function open(
  browser: Browser,
  options: object,
  device: string,
  signIn = true,
): Promise<{ context: BrowserContext; page: Page }> {
  const context = await browser.newContext(options)
  const page = await context.newPage()
  await page.clock.install({ time: NOW })
  page.on('pageerror', (e) => {
    throw e
  })
  await page.goto('/')
  if (signIn) {
    await fillSignIn(page, PASSWORD, device)
    await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
    await synced(page)
  }
  return { context, page }
}
export async function fillSignIn(page: Page, password: string, device: string) {
  await page.getByLabel('Username').fill(USER)
  await page.getByLabel('Password').fill(password)
  await page.getByLabel('Name this device').fill(device)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
}
export const synced = (page: Page) => expect(page.locator('.sync.synced')).toBeAttached({ timeout: 15000 })
export const row = (page: Page, text: string) => page.locator('.page').first().locator('.row', { hasText: text })
export async function log(page: Page, text: string, pen: 'Task' | 'Event' | 'Note') {
  await page.getByLabel('New bullet').fill(text)
  await page.locator('.pens').getByRole('button', { name: pen }).click()
}
