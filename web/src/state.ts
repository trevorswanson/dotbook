import { effect, signal } from '@preact/signals'
import { type Account, Leaving, mayTakeOver } from './core/account'
import { Clock, randomId } from './core/clock'
import { type Day, dayOf, timeLabel } from './core/dates'
import { IdbDisk } from './core/disk'
import { Http } from './core/http'
import { Journal, type Undo } from './core/journal'
import {
  fromCode,
  getKey,
  type Held,
  hold,
  keyInfo,
  keysToKeep,
  lock,
  move,
  newLock,
  newRecovery,
  openLock,
  prove,
} from './core/lock'
import { finish, make, secretsFrom } from './core/passkey'
import { newJournalKey, SealedLink } from './core/seal'
import { fromPassword, type Kdf, newKdf, signInSecret } from './core/secret'
import { Store } from './core/store'
import { exchange, type Link, Refused, SignInNeeded, Syncer, type SyncState } from './core/sync'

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

// ---- an encrypted journal ----

let held: Held | null = null
/** Whether this browser has the key of an encrypted journal. */
export const hasKey = signal(false)
async function keep(keys: Held | null) {
  await disk.saveKeys(keys)
  held = keys
  hasKey.value = !!keys
}

let wrong = '' // a proof that the server didn't take, so that it isn't sent again
/** Another tab may have opened, encrypted or decrypted the journal, or this device signed in again. */
async function catchUp(refusal: string): Promise<boolean> {
  const before = held?.proof
  held = await disk.keys()
  hasKey.value = !!held
  if (refusal === 'not_sealed') return !held && !!before
  if (!held || held.proof === wrong) return false
  try {
    await prove(http, held)
    return true
  } catch (e) {
    if (e instanceof SignInNeeded && e.message === 'wrong_password') wrong = held.proof
    return false
  }
}

/** Encrypts for as long as this browser has a key, whatever the server says about the journal. */
const link: Link = {
  async sync(body, signal) {
    const send = () => (held ? new SealedLink(http, held) : http).sync(body, signal)
    try {
      return await send()
    } catch (e) {
      if (e instanceof Refused && /^(not_)?sealed$/.test(e.message) && (await catchUp(e.message))) return send()
      throw e
    }
  },
  wait: (meta, signal) => http.wait(meta, signal),
}

/** Which password opens the journal, and whether the account has another one to lock it with from now on. */
export async function howToUnlock() {
  const { own } = await keyInfo(http)
  return { own, password: account.value?.password !== false }
}

/**
 * Opens the journal with its password or the recovery code. next is a password to lock it with from now on: the account's,
 * where it has one.
 */
export async function unlock(by: { password: string } | { code: string }, next?: string) {
  const { key, secret } = await getKey(http, by)
  if (next !== undefined) {
    const username = account.value?.username ?? ''
    const kdf = account.value?.password === false ? newKdf() : await kdfOf(username)
    const current = 'code' in by ? { recovery: secret } : { current: secret }
    await http.call('POST', '/api/key/lock', { ...current, new: await newLock(next, key, kdf) })
  }
  const keys = await hold(key)
  await prove(http, keys)
  await keep(keys)
  syncer?.nudge()
}

/** Goes on without encryption, after it was turned off on another device. */
export async function dropKey() {
  await keep(null)
  syncer.nudge()
}

/** Runs something that replaces the journal on the server, with the usual sync out of the way. */
async function replace(work: () => Promise<void>) {
  syncer.stop()
  try {
    await work()
  } finally {
    syncer.start()
    void whoAmI()
  }
}

/**
 * password is the account's, or for an account without one a password for the journal. A journal that is encrypted already
 * gets a new key.
 */
export async function encrypt(password: string, code: string) {
  const key = newJournalKey()
  const mine = await hold(key)
  const username = account.value?.username ?? ''
  const kdf = account.value?.password === false ? newKdf() : await kdfOf(username)
  const keys = await keysToKeep(mine, key, password, code, kdf)
  const own = account.value?.sealed && account.value.password === false
  const current = own ? (await getKey(http, { password })).secret : keys.secret
  await replace(async () => {
    await move(journal.store, link, http, current, { held: mine, keys }, new AbortController().signal)
    await keep(mine)
  })
}
export async function decrypt(password: string) {
  const { secret } = await getKey(http, { password })
  await replace(async () => {
    await move(journal.store, link, http, secret, null, new AbortController().signal)
    await keep(null)
  })
}
/** Goes on with an empty journal when nothing opens the encrypted one. The server keeps that for a month. */
export async function startAgain(password: string) {
  const username = account.value?.username ?? ''
  const current = account.value?.password === false ? '' : await secretFor(username, password)
  await replace(async () => {
    await http.call('POST', '/api/shelf', { current })
    await keep(null)
  })
}
/** Goes back to it with its recovery code. This device then adds what was written since. */
export async function bringBack(code: string, password: string) {
  const s = await fromCode(code)
  const out = await http.call<{ lock: string }>('POST', '/api/shelf/key', { recovery: s.secret })
  const key = await openLock(s.unlock, 'recovery', out.lock)
  const mine = await hold(key)
  const kdf = account.value?.password === false ? newKdf() : await kdfOf(account.value?.username ?? '')
  const rest = { recovery: s.secret, proof: mine.proof, new: await newLock(password, key, kdf) }
  await replace(async () => {
    const { signal } = new AbortController()
    for (let n = 0; ; n++) {
      await exchange(journal.store, link, signal)
      try {
        await http.call('POST', '/api/shelf/restore', { ...journal.store.meta, ...rest })
        break
      } catch (e) {
        if (!(e instanceof Error) || e.message !== 'behind' || n > 4) throw e
      }
    }
    await keep(mine)
  })
}
/** Checks a password before the person is shown a code to write down. For a new key it is the one that signs in. */
export async function checkPassword(password: string, newKey = false) {
  if (account.value?.sealed && !(newKey && account.value.password !== false)) await getKey(http, { password })
  else if (account.value?.password !== false) {
    const username = account.value?.username ?? ''
    await http.call('POST', '/api/password/check', { current: await secretFor(username, password) })
  }
}
export async function changeRecovery(password: string, code: string) {
  const { key, secret } = await getKey(http, { password })
  await http.call('POST', '/api/key/recovery', { current: secret, ...(await newRecovery(code, key)) })
}
export async function changeJournalPassword(current: string, password: string) {
  const { key, secret } = await getKey(http, { password: current })
  await http.call('POST', '/api/key/lock', { current: secret, new: await newLock(password, key) })
}

/** For someone who forgot their password but has the recovery code. */
export async function recover(username: string, code: string, password: string, device: string) {
  const mine = account.value
  if (deviceId() && mine?.username && mine.username !== username.trim().toLowerCase())
    throw new OtherAccount(mine.username)
  const s = await fromCode(code)
  const who = { username, recovery: s.secret }
  const out = await http.call<{ lock: string }>('POST', '/api/recover', who)
  const key = await openLock(s.unlock, 'recovery', out.lock)
  await enter('/api/recover/finish', { ...who, new: await newLock(password, key) }, device, await hold(key))
}

const MONTH = 30 * 86400_000
let erased = false
/** The server can't tell what was deleted from an encrypted journal, so the devices empty it. */
function eraseOld() {
  if (!held || erased) return
  erased = true
  journal.erase(Date.now() - MONTH)
}

// ---- the journal ----

export async function openJournal() {
  // Two tabs share a device but need their own clocks, so each adds two letters.
  const store = new Store(new Clock((deviceId() ?? 'new') + randomId(2)), disk)
  store.onSaveError = () =>
    say('This browser could not save. Free up space, and keep the page open until it has synced.')
  disk.onOtherTab = (recs, pending) => store.absorb(recs, pending)
  await store.load()
  held = await disk.keys()
  hasKey.value = !!held
  journal = new Journal(store)
  journal.onRead = () => void version.value
  store.subscribe(() => {
    version.value++
  })
  syncer = new Syncer(
    store,
    link,
    (s) => {
      syncState.value = s
      if (s === 'synced') eraseOld()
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
const enter = async (path: string, body: object, device: string, key?: Unlocks) =>
  settle(await arriving(http.call<Entered>('POST', path, { ...body, device, cookie: true }), device), key)

/** Set when someone signs in to an account that was deleted, until they have said what to do with it. */
export const left = signal<{ to: Leaving; device: string } | null>(null)
async function arriving<T>(signingIn: Promise<T>, device = '') {
  try {
    return await signingIn
  } catch (e) {
    if (e instanceof Leaving) left.value = { to: e, device }
    throw e
  }
}
/** Takes back that the account was deleted. */
export async function stay(to: Leaving, device: string) {
  await enter('/api/stay', { ticket: to.ticket }, device)
  left.value = null
}
/** The journal in this browser goes too, if it is that account's. */
export async function eraseNow(to: Leaving) {
  await http.call('POST', '/api/stay', { ticket: to.ticket, erase: true })
  if (deviceId() && account.value?.id === to.account) await signOut()
}
/** Deletes the account. The server keeps it for two weeks, this browser keeps nothing. */
export async function deleteAccount(password: string) {
  const me = account.value
  if (!me) return
  await http.call('POST', '/api/leave', {
    current: me.password === false ? '' : await secretFor(me.username, password),
  })
  await signOut()
}

/** What this sign-in can open an encrypted journal with: a password that was just typed, or the key itself. */
type Unlocks = { password: string } | Held

async function settle(out: Entered, key?: Unlocks) {
  const mine = account.value
  if (deviceId() && !mayTakeOver(mine, out.account)) {
    await http.call('POST', '/api/logout', {})
    throw new OtherAccount(mine?.username ?? '')
  }
  remember(out.account)
  localStorage.setItem(DEVICE, out.device.id)
  if (out.account.sealed && key) {
    try {
      if ('proof' in key) {
        await prove(http, key)
        await keep(key)
      } else if (!(await keyInfo(http)).own) await unlock(key)
    } catch (e) {
      console.warn(e) // the app asks for the password again
    }
  }
  if (ready.value === 'open') syncer.nudge()
  else await openJournal()
}

/** Signs in with a passkey, which also opens an encrypted journal if it was allowed to. */
export async function signInWithPasskey(device: string) {
  const { out, secrets } = await arriving(finish<Entered>(http, null, { device, cookie: true }), device)
  const key = out.lock && secrets ? await openLock(secrets.unlock, 'passkey', out.lock) : null
  await settle(out, key ? await hold(key) : undefined)
  return !!key
}
/** Returns false for a passkey that can't open the encrypted journal. current is the account's password, or the journal's. */
export async function addPasskey(name: string, current: string, others: string[]) {
  const me = account.value
  if (!me) return
  const secret = me.password === false ? '' : await secretFor(me.username, current)
  if (me.sealed && me.password === false) await getKey(http, { password: current }) // to say so before there is a passkey
  const { id, opens } = await make(http, me, secret, name, others)
  if (!me.sealed) return
  if (!opens || (me.password !== false && (await keyInfo(http)).own)) return false
  return letPasskeyOpen(id, current)
}
/** password is the one that opens the journal. */
export async function letPasskeyOpen(id: string, password: string) {
  const { key, secret } = await getKey(http, { password })
  const mine = await secretsFrom(id)
  if (!mine) return false
  const body = { current: secret, secret: mine.secret, lock: await lock(mine.unlock, 'passkey', key) }
  await http.call('POST', `/api/passkeys/${id}/lock`, body)
  return true
}

const newLogin = async (password: string) => {
  const kdf = newKdf()
  return { kdf, secret: await signInSecret(password, kdf) }
}
const kdfOf = async (username: string) => (await http.call<{ kdf: Kdf }>('POST', '/api/kdf', { username })).kdf
const secretFor = async (username: string, password: string) => signInSecret(password, await kdfOf(username))

export const signIn = async (username: string, password: string, device: string) =>
  enter('/api/login', { username, secret: await secretFor(username, password) }, device, { password })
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
  const out = await arriving(
    http.call<Entered | { linked: true; account: Account } | { new: true; username: string }>(
      'POST',
      '/api/provider/finish',
      { ticket, device, cookie: true, username },
    ),
    device,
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
export async function changePassword(username: string, current: string, password: string, keep: boolean) {
  const old = await fromPassword(current, await kdfOf(username))
  const body = { current: old.secret, keep }
  // The same password opens the journal, unless it was reset since.
  if (!account.value?.sealed || (await keyInfo(http)).own)
    return http.call('POST', '/api/password', { ...body, ...(await newLogin(password)) })
  const { key } = await getKey(http, { password: current })
  return http.call('POST', '/api/password', { ...body, ...(await newLock(password, key)) })
}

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
