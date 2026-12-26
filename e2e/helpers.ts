import { type Browser, type BrowserContext, expect, type Page } from '@playwright/test'
import { NOW, PASSWORD } from './seed'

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
    await page.getByLabel('Password').fill(PASSWORD)
    await page.getByLabel('Name this device').fill(device)
    await page.getByRole('button', { name: 'Sign in' }).click()
    await expect(page.getByRole('heading', { name: 'Wednesday, March 10' })).toBeVisible()
    await synced(page)
  }
  return { context, page }
}
export const synced = (page: Page) => expect(page.locator('.sync.synced')).toBeAttached({ timeout: 15000 })
export const row = (page: Page, text: string) => page.locator('.page').first().locator('.row', { hasText: text })
export async function log(page: Page, text: string, pen: 'Task' | 'Event' | 'Note') {
  await page.getByLabel('New bullet').fill(text)
  await page.locator('.pens').getByRole('button', { name: pen }).click()
}
