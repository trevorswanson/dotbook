import { effect, signal } from '@preact/signals'
import { Clock, randomId } from './core/clock'
import { type Day, dayOf, timeLabel } from './core/dates'
import { IdbDisk } from './core/disk'
import { Http } from './core/http'
import { Journal, type Undo } from './core/journal'
import { Store } from './core/store'
import { Syncer, type SyncState } from './core/sync'

export const http = new Http()
export const version = signal(0)
export const today = signal<Day>(dayOf(new Date()))
export const path = signal(location.pathname)
export const syncState = signal<SyncState>('syncing')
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
  syncer = new Syncer(store, http, (s) => {
    syncState.value = s
  })
  syncer.start()
  ready.value = 'open'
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

export async function signIn(password: string, device: string) {
  const out = await http.call<{ device: { id: string } }>('POST', '/api/login', { password, device, cookie: true })
  localStorage.setItem(DEVICE, out.device.id)
  if (ready.value === 'open') syncer.nudge()
  else await openJournal()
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
