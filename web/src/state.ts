import { effect, signal } from '@preact/signals'
import { type Account, mayTakeOver } from './core/account'
import { Clock, randomId } from './core/clock'
import { type Day, dayOf, timeLabel } from './core/dates'
import { IdbDisk } from './core/disk'
import { Http } from './core/http'
import { Journal, type Undo } from './core/journal'
import { type Kdf, newKdf, signInSecret } from './core/secret'
import { Store } from './core/store'
import { Syncer, type SyncState } from './core/sync'

export const http = new Http()
export const version = signal(0)
export const today = signal<Day>(dayOf(new Date()))
export const path = signal(location.pathname)
export const syncState = signal<SyncState>('syncing')
const SYNCED = 'dotbook-synced'
/** When this browser and the server last had the same journal. 0 before the first time. */
export const syncedAt = signal(Number(localStorage.getItem(SYNCED) ?? 0))
export const toast = signal<{ text: string; undo?: Undo; key: number } | null>(null)
export const opened = signal<string | null>(null)
export const ready = signal<'loading' | 'signin' | 'open' | 'broken'>('loading')

const disk = new IdbDisk()
export let journal: Journal
export let syncer: Syncer

/** A time as the person wants to read it. */
export const clock = (t: string) => timeLabel(t, journal.hours24)

const DEVICE = 'dotbook-device'
export const deviceId = () => localStorage.getItem(DEVICE)

const ACCOUNT = 'dotbook-account'
/** Whose journal this browser has. */
export const account = signal<Account | null>(JSON.parse(localStorage.getItem(ACCOUNT) ?? 'null'))
function remember(a: Account) {
  localStorage.setItem(ACCOUNT, JSON.stringify(a))
  account.value = a
}
export async function whoAmI() {
  try {
    remember((await http.call<{ account: Account }>('GET', '/api/me')).account)
  } catch {
    /* offline: what was known before will do */
  }
}

export async function openJournal() {
  // Two tabs share a device but need their own clocks, so each adds two letters.
  const store = new Store(new Clock((deviceId() ?? 'new') + randomId(2)), disk)
  store.onSaveError = () =>
    say('This browser could not save. Free up space, and keep the page open until it has synced.')
  disk.onOtherTab = (recs, pending) => store.absorb(recs, pending)
  await store.load()
  journal = new Journal(store)
  journal.onRead = () => void version.value
  store.subscribe(() => {
    version.value++
  })
  syncer = new Syncer(
    store,
    http,
    (s) => {
      syncState.value = s
    },
    () => {
      syncedAt.value = Date.now()
      localStorage.setItem(SYNCED, String(syncedAt.value))
    },
  )
  syncer.start()
  ready.value = 'open'
  if (!account.value) void whoAmI()
  void navigator.storage?.persist?.()
}

export async function start() {
  try {
    if (deviceId()) await openJournal()
    else ready.value = 'signin'
  } catch (e) {
    console.error(e)
    ready.value = 'broken'
  }
}

/** Signing in to another account over a journal that is here would send that journal to it. */
export class OtherAccount extends Error {
  constructor(public username: string) {
    super('other_account')
  }
}

interface Entered {
  account: Account
  device: { id: string }
}
const enter = async (path: string, body: object, device: string) =>
  settle(await http.call<Entered>('POST', path, { ...body, device, cookie: true }))

async function settle(out: Entered) {
  const mine = account.value
  if (deviceId() && !mayTakeOver(mine, out.account)) {
    await http.call('POST', '/api/logout', {})
    throw new OtherAccount(mine?.username ?? '')
  }
  remember(out.account)
  localStorage.setItem(DEVICE, out.device.id)
  if (ready.value === 'open') syncer.nudge()
  else await openJournal()
}

const newLogin = async (password: string) => {
  const kdf = newKdf()
  return { kdf, secret: await signInSecret(password, kdf) }
}
async function secretFor(username: string, password: string) {
  const { kdf } = await http.call<{ kdf: Kdf }>('POST', '/api/kdf', { username })
  return signInSecret(password, kdf)
}

export const signIn = async (username: string, password: string, device: string) =>
  enter('/api/login', { username, secret: await secretFor(username, password) }, device)
/** Names the first account. serverPassword shows that this is its owner. */
export const claim = async (serverPassword: string, username: string, password: string, device: string) =>
  enter('/api/claim', { password: serverPassword, username, ...(await newLogin(password)) }, device)
/** Uses an invite to make an account. Only for a browser without a journal, which would otherwise go to the new account. */
export const join = async (code: string, username: string, password: string, device: string) =>
  enter('/api/join', { code, username, ...(await newLogin(password)) }, device)
export const setEmail = async (username: string, current: string, email: string) =>
  http.call('POST', '/api/email', { email, current: await secretFor(username, current) })
export async function resetPassword(code: string, username: string, password: string, device: string) {
  const mine = account.value
  if (deviceId() && mine?.username && mine.username !== username) throw new OtherAccount(mine.username)
  await enter('/api/reset', { code, ...(await newLogin(password)) }, device)
}
/** Opens the page of the sign-in provider. With link, the current password and the account to link to it. */
export async function toProvider(link?: { username: string; current: string }) {
  const body = link ? { link: true, current: await secretFor(link.username, link.current) } : {}
  location.href = (await http.call<{ url: string }>('POST', '/api/provider/start', body)).url
}
/** Hands in what the provider's page sent back. Someone new gets a suggestion for a username, and calls this again with it. */
export async function fromProvider(ticket: string, device: string, username?: string) {
  const out = await http.call<Entered | { linked: true; account: Account } | { new: true; username: string }>(
    'POST',
    '/api/provider/finish',
    { ticket, device, cookie: true, username },
  )
  if ('new' in out) return { suggestion: out.username }
  if ('linked' in out) {
    remember(out.account)
    return { linked: true }
  }
  await settle(out)
  return {}
}
export async function unlinkProvider() {
  await http.call('DELETE', '/api/provider/link')
  await whoAmI()
}
export const changePassword = async (username: string, current: string, password: string, keep: boolean) =>
  http.call('POST', '/api/password', {
    current: await secretFor(username, current),
    ...(await newLogin(password)),
    keep,
  })

export async function signOut() {
  syncer.stop()
  try {
    await http.call('POST', '/api/logout', {})
  } catch {
    /* offline: the device can be removed from another one */
  }
  await journal.store.saved()
  await disk.erase()
  localStorage.removeItem(DEVICE)
  localStorage.removeItem(ACCOUNT)
  localStorage.removeItem(SYNCED)
  location.href = '/'
}

/** Whether this page was reached with Back or Forward, where the browser scrolls to the place that was left. */
export let returned = false

export function go(to: string, replace = false) {
  if (to === path.value) return
  returned = false
  history[replace ? 'replaceState' : 'pushState'](null, '', to)
  path.value = location.pathname
  scrollTo(0, 0)
}
addEventListener('popstate', () => {
  returned = true
  path.value = location.pathname
  opened.value = null
})
addEventListener('online', () => syncer?.nudge())
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState !== 'visible') return
  today.value = dayOf(new Date())
  syncer?.nudge()
})
setInterval(() => {
  today.value = dayOf(new Date())
}, 30000)

let count = 0
export function say(text: string, undo?: Undo) {
  toast.value = { text, undo, key: ++count }
}
effect(() => {
  const t = toast.value
  if (!t) return
  const timer = setTimeout(
    () => {
      toast.value = null
    },
    t.undo ? 7000 : 4000,
  )
  return () => clearTimeout(timer)
})
