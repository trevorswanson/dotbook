import AxeBuilder from '@axe-core/playwright'
import { type Browser, expect, type Page, test } from '@playwright/test'
import { log, open, phone, row, synced } from './helpers'

const FIRST = 'violet kettle harbor sunrise'

const look = async (page: Page, name: string) => {
  await page.screenshot({ path: `shots/${name}.png` })
  const { violations } = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag22aa']).analyze()
  expect.soft(violations.map((v) => `${name}: ${v.id} ${v.nodes[0].html}`)).toEqual([])
}

/** Gives a page what a phone has: a place that keeps passkeys. Copies of what it keeps sign in, but have another secret. */
async function keeper(page: Page, credentials: object[] = [], hasPrf = true) {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  const { authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: {
      protocol: 'ctap2',
      ctap2Version: 'ctap2_1',
      transport: 'internal',
      hasResidentKey: true,
      hasUserVerification: true,
      isUserVerified: true,
      automaticPresenceSimulation: true,
      hasPrf,
    },
  })
  // biome-ignore lint/suspicious/noExplicitAny: it only goes back in
  for (const credential of credentials as any[])
    await cdp.send('WebAuthn.addCredential', { authenticatorId, credential })
  return async () => (await cdp.send('WebAuthn.getCredentials', { authenticatorId })).credentials
}

const start = async (browser: Browser) => {
  const { page } = await open(browser, phone, '', false)
  return page
}

test('a passkey signs in, and opens an encrypted journal', async ({ browser }) => {
  test.setTimeout(90_000)
  const admin = await open(browser, phone, 'Laptop')
  await admin.page.goto('/people')
  await admin.page.getByRole('button', { name: 'Invite', exact: true }).click()
  await admin.page.getByRole('button', { name: 'Make a link' }).click()
  const invite = await admin.page.getByLabel('Link').inputValue()

  const mine = await start(browser)
  await expect(mine.getByRole('button', { name: 'Use a passkey' })).toHaveCount(0) // nobody has one yet
  await mine.goto(invite)
  await mine.getByLabel('Username').fill('casey')
  await mine.getByLabel('New password', { exact: true }).fill(FIRST)
  await mine.getByLabel('New password again').fill(FIRST)
  await mine.getByRole('button', { name: 'Create the account' }).click()
  await log(mine, 'Only for my own eyes', 'Note')
  await synced(mine)
  const kept = await keeper(mine)
  await mine.goto('/settings')
  const add = async (name: string, password: string) => {
    await mine.getByRole('button', { name: 'Add a passkey' }).click()
    await mine.getByLabel('Your password').fill(password)
    await mine.getByLabel('Name', { exact: true }).fill(name)
    await mine.getByRole('dialog').getByRole('button', { name: 'Continue' }).click()
  }
  await add('My phone', 'not the password')
  await expect(mine.getByRole('alert')).toHaveText('That password is not right.')
  await look(mine, 'phone-passkey-add')
  await mine.getByLabel('Your password').fill(FIRST)
  await mine.getByRole('dialog').getByRole('button', { name: 'Continue' }).click()
  await expect(mine.getByText('My phone was added')).toBeVisible()

  const other = await start(browser)
  await keeper(other, await kept())
  await other.reload()
  await look(other, 'phone-signin-passkey')
  await other.getByRole('button', { name: 'Use a passkey' }).click()
  await expect(row(other, 'Only for my own eyes')).toBeVisible()

  // Encrypted. The passkey from before signs in, but opens nothing until it is allowed to.
  await mine.getByRole('button', { name: 'Encrypt' }).click()
  await mine.getByLabel('Your password').fill(FIRST)
  await mine.getByRole('button', { name: 'Continue' }).click()
  const code = (await mine.locator('pre.code').textContent()) ?? ''
  await mine.getByRole('button', { name: 'I have saved it' }).click()
  await mine.getByLabel('The last 8').fill(code.slice(-9))
  await mine.getByRole('button', { name: 'Encrypt my journal' }).click()
  await expect(mine.getByText('only signs in')).toBeVisible()
  await other.getByRole('button', { name: 'Locked', exact: true }).click()
  await other.getByRole('dialog').getByRole('button', { name: 'Use a passkey' }).click()
  await expect(other.getByRole('alert')).toContainText('was not allowed to open your journal')
  await mine.getByRole('button', { name: 'Let it open' }).click()
  await mine.getByLabel('The password that opens your journal').fill(FIRST)
  await mine.getByRole('dialog').getByRole('button', { name: 'Continue' }).click()
  await expect(mine.getByText('My phone opens your journal now')).toBeVisible()
  await expect(mine.getByText('opens your journal', { exact: false }).first()).toBeVisible()
  await look(mine, 'phone-passkeys')
  // The browser is signed out, and the same passkey opens everything again.
  await mine.getByRole('button', { name: 'Sign out of this browser' }).click()
  await mine.getByRole('dialog').getByRole('button', { name: 'Sign out', exact: true }).click()
  await mine.getByRole('button', { name: 'Use a passkey' }).click()
  await synced(mine)
  await mine.goto('/')
  await expect(row(mine, 'Only for my own eyes')).toBeVisible()
  await synced(mine)

  // For the Android app: the page ends in a link with a ticket and a closed box.
  const pair = await mine.evaluate(async () => {
    const k = await crypto.subtle.generateKey({ name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits'])
    const raw = new Uint8Array(await crypto.subtle.exportKey('raw', k.publicKey))
    return btoa(String.fromCharCode(...raw))
      .replaceAll('+', '-')
      .replaceAll('/', '_')
      .replace(/=/g, '')
  })
  const { url } = await (
    await mine.request.post('/api/passkey/start', {
      headers: { 'X-Dotbook': '1' },
      data: { app: 'io.github.trevorswanson.dotbook', challenge: 'ab'.repeat(32) },
    })
  ).json()
  await mine.goto('about:blank')
  await mine.goto(`${url}&key=${pair}`)
  await look(mine, 'phone-passkey-app')
  await mine.getByRole('button', { name: 'Use a passkey' }).click()
  const back = await mine.getByRole('link', { name: 'Go back to Dotbook' }).getAttribute('href')
  expect(back).toMatch(
    /^intent:\/provider\?ticket=[\w-]{43}&key=[\w-]{167,}#Intent;scheme=io\.github\.trevorswanson\.dotbook;package=io\.github\.trevorswanson\.dotbook;end$/,
  )

  // Not in the same tab: Chromium takes no more clicks there while it looks for an app to open the link with.
  await other.goto('/settings')
  await other.getByRole('button', { name: 'Remove My phone' }).click()
  await expect(other.getByText('does not sign in any more')).toBeVisible()
  await expect(other.getByRole('button', { name: 'Remove My phone' })).toHaveCount(0)
  await admin.page.goto('/people')
  await admin.page.getByRole('button', { name: 'Manage casey' }).click()
  await admin.page.getByRole('button', { name: 'Delete' }).click()
  await admin.page.getByRole('button', { name: 'Delete' }).click()
  await expect(admin.page.getByText('was deleted')).toBeVisible()
  await admin.context.close()
})
