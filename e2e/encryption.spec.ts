import AxeBuilder from '@axe-core/playwright'
import { type Browser, expect, type Page, test } from '@playwright/test'
import { desktop, log, open, phone, row, synced } from './helpers'

const FIRST = 'violet kettle harbor sunrise'
const SECOND = 'copper lantern orchard window'
const THIRD = 'granite pepper meadow whistle'

const look = async (page: Page, name: string) => {
  await page.screenshot({ path: `shots/${name}.png` })
  const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()
  expect.soft(violations.map((v) => `${name}: ${v.id} ${v.nodes[0].html}`)).toEqual([])
}
const fresh = async (page: Page, password: string) => {
  await page.getByLabel('New password', { exact: true }).fill(password)
  await page.getByLabel('New password again').fill(password)
}
const signIn = async (browser: Browser, size: object, password: string) => {
  const { page } = await open(browser, size, '', false)
  await page.getByLabel('Username').fill('casey')
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in', exact: true }).click()
  return page
}

test('encrypt a journal, open it elsewhere, lose the password, and turn it off', async ({ browser }) => {
  test.setTimeout(90_000)
  const admin = await open(browser, desktop, 'Laptop')
  const link = async (press: () => Promise<void>) => {
    await admin.page.goto('/people')
    await press()
    await admin.page.getByRole('button', { name: 'Make a link' }).click()
    return admin.page.getByLabel('Link').inputValue()
  }
  const invite = await link(() => admin.page.getByRole('button', { name: 'Invite', exact: true }).click())
  const { page: mine } = await open(browser, phone, '', false)
  await mine.goto(invite)
  await mine.getByLabel('Username').fill('casey')
  await fresh(mine, FIRST)
  await mine.getByRole('button', { name: 'Create the account' }).click()
  await synced(mine)
  await log(mine, 'Only for my own eyes', 'Note')
  await synced(mine)
  const old = await signIn(browser, desktop, FIRST) // signed in before
  await expect(row(old, 'Only for my own eyes')).toBeVisible()

  await mine.goto('/settings')
  await mine.getByRole('button', { name: 'Encrypt' }).click()
  await look(mine, 'phone-encrypt')
  await mine.getByLabel('Your password').fill('not the password')
  await mine.getByRole('button', { name: 'Continue' }).click()
  await expect(mine.getByRole('alert')).toHaveText('That password is not right.')
  await mine.getByLabel('Your password').fill(FIRST)
  await mine.getByRole('button', { name: 'Continue' }).click()
  await expect(mine.getByRole('heading', { name: 'Your recovery code' })).toBeVisible()
  const code = (await mine.locator('pre.code').textContent()) ?? ''
  expect(code).toMatch(/^(\w{4}-){6}\w{4}$/)
  await look(mine, 'phone-recovery-code')
  await mine.getByRole('button', { name: 'I have saved it' }).click()
  await mine.getByLabel('The last 8').fill('0000 0000')
  await mine.getByRole('button', { name: 'Encrypt my journal' }).click()
  await expect(mine.getByRole('alert')).toContainText('not the end of your code')
  await mine.getByLabel('The last 8').fill(code.slice(-9).toLowerCase())
  await mine.getByRole('button', { name: 'Encrypt my journal' }).click()
  await expect(mine.getByText('Only your devices can read your journal.')).toBeVisible()
  await synced(mine)
  await look(mine, 'phone-encrypted')
  const seen = await mine.evaluate(async () => (await fetch('/api/export', { headers: { 'X-Dotbook': '1' } })).text())
  expect(seen).toContain('"type":"x"')
  expect(seen).not.toContain('my own eyes')
  const file = mine.waitForEvent('download')
  await mine.getByRole('button', { name: 'Download everything' }).click()
  const text = await (await (await file).createReadStream()).toArray()
  expect(Buffer.concat(text).toString()).toContain('Only for my own eyes')

  // The other browser notices, keeps what is written there, and opens with the password.
  await log(old, 'Written before I knew', 'Note')
  await old.getByRole('button', { name: 'Locked', exact: true }).click()
  await expect(old.getByLabel('Password')).toBeVisible()
  await look(old, 'desktop-unlock')
  await old.getByRole('dialog').getByLabel('Password').fill(FIRST)
  await old.getByRole('dialog').getByRole('button', { name: 'Unlock', exact: true }).click()
  await synced(old)
  await mine.goto('/')
  await expect(row(mine, 'Written before I knew')).toBeVisible()

  // A new browser opens it with the password that signs in. It still does after a reload.
  const other = await signIn(browser, phone, FIRST)
  await expect(row(other, 'Only for my own eyes')).toBeVisible()
  await other.reload()
  await synced(other)

  // The admin's link sets a password that doesn't open the journal. The code does, and locks it with the new password.
  const reset = await link(() => admin.page.getByRole('button', { name: 'Manage casey' }).click())
  const { page: again } = await open(browser, phone, '', false)
  await again.goto(reset)
  await expect(again.getByText('a new password alone does not open it')).toBeVisible()
  await fresh(again, SECOND)
  await again.getByRole('button', { name: 'Save the password' }).click()
  await expect(again.getByRole('heading', { name: 'Unlock your journal' })).toBeVisible()
  await look(again, 'phone-unlock-reset')
  await again.getByRole('button', { name: 'Use your recovery code instead' }).click()
  await again.getByLabel('Recovery code').fill(code)
  await again.getByLabel('The password you sign in with now').fill(SECOND)
  await again.getByRole('button', { name: 'Unlock', exact: true }).click()
  await expect(row(again, 'Only for my own eyes')).toBeVisible()

  // Without any password, and without the admin.
  const { page: lost } = await open(browser, phone, '', false)
  await lost.getByRole('link', { name: 'Forgot your password?' }).click()
  await lost.getByRole('link', { name: 'use your recovery code' }).click()
  await lost.getByLabel('Username').fill('casey')
  await lost.getByLabel('Recovery code').fill('1234')
  await fresh(lost, THIRD)
  await lost.getByRole('button', { name: 'Save the password' }).click()
  await expect(lost.getByRole('alert')).toContainText('28 letters and digits')
  await look(lost, 'phone-recover')
  await lost.getByLabel('Recovery code').fill(code)
  await lost.getByRole('button', { name: 'Save the password' }).click()
  await expect(row(lost, 'Only for my own eyes')).toBeVisible()

  // Changing the password goes on opening the journal, and so does a new code.
  await lost.goto('/settings')
  await lost.getByRole('button', { name: 'Change password' }).click()
  await lost.getByLabel('Current password').fill(THIRD)
  await fresh(lost, FIRST)
  await lost.getByRole('dialog').getByRole('button', { name: 'Change password' }).click()
  await expect(lost.getByText('Your password was changed')).toBeVisible()
  await lost.getByRole('button', { name: 'New code' }).click()
  await lost.getByLabel('The password that opens').fill(FIRST)
  await lost.getByRole('button', { name: 'Continue' }).click()
  const next = (await lost.locator('pre.code').textContent()) ?? ''
  await lost.getByRole('button', { name: 'I have saved it' }).click()
  await lost.getByLabel('The last 8').fill(next.slice(-9))
  await lost.getByRole('button', { name: 'Use this code' }).click()
  await expect(lost.getByText('old recovery code does not work')).toBeVisible()
  const last = await signIn(browser, desktop, FIRST)
  await expect(row(last, 'Only for my own eyes')).toBeVisible()

  // Off again. Another browser doesn't go along by itself.
  await lost.getByRole('button', { name: 'Turn off' }).click()
  await lost.getByLabel('The password that opens').fill(FIRST)
  await lost.getByRole('button', { name: 'Turn off encryption' }).click()
  await expect(lost.getByText('Whoever runs the server can read')).toBeVisible()
  await last.getByRole('button', { name: 'Encryption is off', exact: true }).click()
  await look(last, 'desktop-turned-off')
  await last.getByRole('button', { name: 'Go on without encryption' }).click()
  await synced(last)
  await expect(row(last, 'Written before I knew')).toBeVisible()

  await admin.page.goto('/people')
  await admin.page.getByRole('button', { name: 'Manage casey' }).click()
  await admin.page.getByRole('button', { name: 'Delete' }).click()
  await admin.page.getByRole('button', { name: 'Delete' }).click()
  await expect(admin.page.getByText('was deleted')).toBeVisible()
  await admin.context.close()
})
