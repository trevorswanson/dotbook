import AxeBuilder from '@axe-core/playwright'
import { expect, type Page, test } from '@playwright/test'
import { desktop, log, open, PASSWORD, phone, row, synced } from './helpers'
import { hasProvider, startProvider } from './provider'

test.skip(!hasProvider, 'needs a server with DOTBOOK_OIDC_ISSUER set')

let stop = () => {}
test.beforeAll(async () => {
  stop = await startProvider()
})
test.afterAll(() => stop())

const look = async (page: Page, name: string) => {
  await page.screenshot({ path: `shots/${name}.png` })
  const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()
  expect.soft(violations.map((v) => `${name}: ${v.id} ${v.nodes[0].html}`)).toEqual([])
}
const signInAs = async (page: Page, who: string) => {
  await page.getByRole('button', { name: 'Sign in with Homelab' }).click()
  await page.getByRole('link', { name: who }).click()
}

test('someone new joins through the provider, once the admin allows it', async ({ browser }) => {
  const dana = await open(browser, phone, '', false)
  await expect(dana.page.getByRole('button', { name: 'Sign in with Homelab' })).toBeVisible()
  await look(dana.page, 'phone-signin-provider')
  await signInAs(dana.page, 'Cancel')
  await expect(dana.page.getByRole('alert')).toContainText('did not let you in')
  await dana.page.getByRole('link', { name: 'Open Dotbook' }).click()
  await signInAs(dana.page, 'dana')
  await expect(dana.page.getByRole('alert')).toContainText('Nobody here is linked')

  const admin = await open(browser, desktop, 'Laptop')
  await admin.page.goto('/people')
  const choice = admin.page.getByRole('group', { name: 'New people who sign in with Homelab' })
  await choice.getByText('Get an account').click()
  await expect(admin.page.getByText('can join now')).toBeVisible()
  await look(admin.page, 'desktop-people-provider')

  await dana.page.goto('/')
  await signInAs(dana.page, 'dana')
  await expect(dana.page.getByRole('heading', { name: 'Create your account' })).toBeVisible()
  await expect(dana.page.getByLabel('Username')).toHaveValue('dana')
  await look(dana.page, 'phone-join-provider')
  await dana.page.getByLabel('Username').fill('robin')
  await dana.page.getByRole('button', { name: 'Create the account' }).click()
  await expect(dana.page.getByRole('alert')).toContainText('already in use')
  await dana.page.getByLabel('Username').fill('dana')
  await dana.page.getByRole('button', { name: 'Create the account' }).click()
  await synced(dana.page)
  await log(dana.page, 'Only for Dana', 'Note')
  await synced(dana.page)
  await dana.page.goto('/settings')
  await expect(dana.page.getByText('You sign in with Homelab, and have no password here.')).toBeVisible()
  await expect(dana.page.getByRole('button', { name: 'Change password' })).toHaveCount(0)

  const again = await open(browser, desktop, '', false)
  await signInAs(again.page, 'dana')
  await expect(row(again.page, 'Only for Dana')).toBeVisible()

  // A browser with a journal makes no account for someone else.
  await admin.page.context().clearCookies()
  await admin.page.goto('/')
  await admin.page.getByRole('button', { name: 'Sign in again', exact: true }).click()
  await signInAs(admin.page, 'nobody')
  await expect(admin.page.getByRole('alert')).toContainText('this browser has the journal of robin')
  await admin.page.goto('/')
  await admin.page.getByRole('button', { name: 'Sign in again', exact: true }).click()
  await signInAs(admin.page, 'dana')
  await expect(admin.page.getByRole('alert')).toContainText('This browser has the journal of robin')
  for (const { context } of [dana, admin, again]) await context.close()
})

test('link an account to the provider, and undo it', async ({ browser }) => {
  const { page, context } = await open(browser, phone, 'Phone')
  await page.goto('/settings')
  await page.getByRole('button', { name: 'Link', exact: true }).click()
  await page.getByLabel('Current password').fill('not the password')
  await page.getByRole('button', { name: 'Continue' }).click()
  await expect(page.getByRole('alert')).toHaveText('That password is not right.')
  await page.getByLabel('Current password').fill(PASSWORD)
  await look(page, 'phone-link-provider')
  await page.getByRole('button', { name: 'Continue' }).click()
  await page.getByRole('link', { name: 'robin.at.work' }).click()
  await expect(page.getByText('You can sign in with Homelab or with your password.')).toBeVisible()

  const other = await open(browser, desktop, '', false)
  await signInAs(other.page, 'robin.at.work')
  await synced(other.page)
  await expect(row(other.page, 'Call the plumber')).toBeVisible()
  await other.context.close()

  await page.getByRole('button', { name: 'Unlink' }).click()
  await expect(page.getByRole('button', { name: 'Link', exact: true })).toBeVisible()
  await context.close()
})
