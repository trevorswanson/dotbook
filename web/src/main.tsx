import '@fontsource-variable/atkinson-hyperlegible-next/wght.css'
import './tokens.css'
import './styles.css'
import { render, type VNode } from 'preact'
import { flushSync } from 'preact/compat'
import { useEffect, useState } from 'preact/hooks'
import { ResetPage, SignIn } from './account'
import { Capture } from './capture'
import { reviewTarget } from './core/capture'
import { addMonths, isMonth, monthOf } from './core/dates'
import { RecoverPage, TurnedOff, Unlock } from './encryption'
import { ItemSheet } from './item'
import { EmailPage, ForgotPage, JoinPage, ProviderPage, RegisterPage } from './join'
import { CollectionPage, CollectionsPage, DayPage, dayFrom, FuturePage, MigratePage, MonthPage } from './pages'
import { AppPasskeyPage } from './passkeys'
import { PeoplePage } from './people'
import { ReviewHome, ReviewPage } from './review'
import { SettingsPage } from './settings'
import { go, journal, path, ready, start, syncState, toast, today } from './state'
import { Link, Sheet, typing } from './ui'

const TABS = [
  { to: '/', name: 'Today', key: 't', icon: 'M6 4.5h12v15H6zM9.5 9h5M9.5 12.5h5' },
  { to: '/month', name: 'Month', key: 'm', icon: 'M5 6h14v13H5zM5 10h14M9 4v3M15 4v3' },
  { to: '/future', name: 'Future', key: 'f', icon: 'M5 12h13M13 7l5 5l-5 5' },
  { to: '/collections', name: 'Collections', key: 'c', icon: 'M5 7h14M5 12h14M5 17h9' },
  { to: '/review', name: 'Review', key: 'r', icon: 'M19 12a7 7 0 1 1-2.2-5.1M19 4.5v3.5h-3.5' },
]
const tabOf = (p: string) =>
  p === '/' || p.startsWith('/day')
    ? '/'
    : p.startsWith('/c')
      ? '/collections'
      : p.startsWith('/migrate')
        ? '/review'
        : '/' + p.split('/')[1]

function Page() {
  const [, a, b, c] = path.value.split('/')
  switch (a) {
    case '':
      return <DayPage day={today.value} />
    case 'day':
      return <DayPage day={dayFrom(b) ?? today.value} />
    case 'month':
      return <MonthPage month={isMonth(b ?? '') ? b : monthOf(today.value)} />
    case 'future':
      return <FuturePage />
    case 'collections':
      return <CollectionsPage />
    case 'c':
      return <CollectionPage key={b} id={b} />
    case 'migrate':
      return <MigratePage key={b} month={b === 'month'} />
    case 'review':
      return b === 'w' || b === 'm' ? <ReviewPage key={b + c} kind={b} period={c} /> : <ReviewHome />
    case 'settings':
      return <SettingsPage />
    case 'people':
      return <PeoplePage />
    case 'share':
      return <SharePage />
  }
  return <DayPage day={today.value} />
}

/** The page that the logging box writes on, and whether that is another page than the one on screen. Nothing where there is no box. */
function target(): { from: string; away: boolean } | null {
  const now = today.value
  const [, a, b, c] = path.value.split('/')
  switch (a) {
    case 'settings':
    case 'people':
    case 'share':
      return null
    case 'day':
      return { from: 'd/' + (dayFrom(b) ?? now), away: false }
    case 'month':
      return { from: 'm/' + (isMonth(b ?? '') ? b : monthOf(now)), away: false }
    case 'future':
      return { from: 'f/' + addMonths(monthOf(now), 1), away: true }
    case 'c':
      return journal.collection(b) ? { from: 'c/' + b, away: false } : { from: 'd/' + now, away: true }
    case 'migrate':
      return { from: b === 'month' ? 'm/' + monthOf(now) : 'd/' + now, away: true }
    case 'review':
      return { from: reviewTarget(`${b}:${c}`, now), away: true }
    case 'collections':
      return { from: 'd/' + now, away: true }
  }
  return { from: 'd/' + now, away: false }
}

/** Text shared from another app, or a quick capture shortcut. */
function SharePage() {
  const q = new URLSearchParams(location.search)
  const text = [q.get('title'), q.get('text'), q.get('url')].filter(Boolean).join(' ')
  return (
    <section class="page">
      <header>
        <h1>Quick log</h1>
      </header>
      <Capture from={'d/' + today.value} start={text} focus inline onDone={() => go('/', true)} />
    </section>
  )
}

const SETTINGS = 'M5 8h7M16 8h3M12 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0M5 16h3M12 16h7M8 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0'
const DOTS = {
  synced: 'Synced',
  syncing: 'Syncing',
  offline: 'Offline',
  signin: 'Sign in again',
  refused: 'Sync problem',
  full: 'Journal is full',
  locked: 'Locked',
  opened: 'Encryption is off',
}

function Shell() {
  const [asking, setAsking] = useState(false)
  const at = tabOf(path.value)
  const state = syncState.value
  const to = target()
  const onDay = at === '/' && !!to
  const asks = state === 'signin' || state === 'locked' || state === 'opened'
  const onSync = () => (asks ? setAsking(true) : go('/settings'))
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (
        e.metaKey ||
        e.ctrlKey ||
        e.altKey ||
        typing() ||
        path.value.startsWith('/migrate') ||
        path.value.startsWith('/review/')
      )
        return
      const tab = TABS.find((t) => t.key === e.key)
      if (tab) {
        e.preventDefault()
        go(tab.to)
      }
      if (e.key === '/') {
        e.preventDefault()
        flushSync(() => go('/collections')) // at once, or the next letters typed would be taken as shortcuts
        document.querySelector<HTMLInputElement>('input[type=search]')?.focus()
      }
    }
    addEventListener('keydown', key)
    return () => removeEventListener('keydown', key)
  }, [])
  return (
    <div class="shell">
      <nav aria-label="Pages">
        {TABS.map((t) => (
          <Link key={t.to} to={t.to} class="tab" aria-current={at === t.to ? 'page' : undefined}>
            <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
              <path d={t.icon} />
            </svg>
            {t.name}
          </Link>
        ))}
        <div class="nav-collections">
          {journal.collections().map((c) => (
            <Link key={c.id} to={'/c/' + c.id} aria-current={path.value === '/c/' + c.id ? 'page' : undefined}>
              {c.title}
            </Link>
          ))}
        </div>
      </nav>
      {(asks || state === 'refused' || state === 'full') && (
        <button type="button" class="trouble" onClick={onSync}>
          {DOTS[state]}
        </button>
      )}
      <div class="corner">
        <button
          type="button"
          class={'sync ' + state}
          onClick={onSync}
          aria-label={`Settings. ${DOTS[state]}`}
          aria-current={at === '/settings' ? 'page' : undefined}
        >
          <svg class="glyph" viewBox="0 0 24 24" aria-hidden="true">
            <path d={SETTINGS} />
          </svg>
          <span>
            Settings<small>{DOTS[state]}</small>
          </span>
          <i />
        </button>
      </div>
      <main>
        <Page />
      </main>
      <div class={`foot ${onDay ? 'on-left' : at === '/month' ? 'on-right' : ''}`}>
        <Toast />
        {/* Kept while hidden, so that a visit to the settings doesn't lose what was typed. */}
        <div class="foot-box" hidden={!to}>
          <Capture
            from={to?.from ?? 'd/' + today.value}
            away={to?.away}
            focus={onDay && matchMedia('(min-width: 1100px)').matches}
          />
        </div>
      </div>
      <ItemSheet />
      {asking && asks && (
        <Sheet title={DOTS[state]} onClose={() => setAsking(false)}>
          {state === 'locked' ? (
            <Unlock done={() => setAsking(false)} />
          ) : state === 'opened' ? (
            <TurnedOff done={() => setAsking(false)} />
          ) : (
            <SignIn again={() => setAsking(false)} />
          )}
        </Sheet>
      )}
    </div>
  )
}

function Toast() {
  const t = toast.value
  return (
    <div class="toasts" role="status">
      {t && (
        <div class="toast" key={t.key}>
          <span>{t.text}</span>
          {t.undo && (
            <button
              type="button"
              onClick={() => {
                t.undo!()
                toast.value = null
              }}
            >
              Undo
            </button>
          )}
        </div>
      )}
    </div>
  )
}

/** Pages that don't need a journal, most of them opened with a link from a mail. */
const ALONE: Record<string, () => VNode> = {
  '/reset': ResetPage,
  '/forgot': ForgotPage,
  '/register': RegisterPage,
  '/join': JoinPage,
  '/email': EmailPage,
  '/provider': ProviderPage,
  '/passkey': AppPasskeyPage,
  '/recover': RecoverPage,
}

export function App() {
  const Alone = ALONE[path.value]
  if (Alone && ready.value !== 'loading')
    return (
      <main class="alone">
        <Alone />
      </main>
    )
  switch (ready.value) {
    case 'loading':
      return null
    case 'signin':
      return (
        <main class="alone">
          <SignIn />
        </main>
      )
    case 'broken':
      return (
        <main class="alone">
          <h1>This browser can't open the journal</h1>
          <p>
            It may be blocking storage, as some private windows do. Your entries on the server are not affected. Try a
            normal window.
          </p>
        </main>
      )
  }
  // There is nothing to show yet in a new browser.
  if (syncState.value === 'locked' && !journal.store.recs.size)
    return (
      <main class="alone">
        <Unlock />
      </main>
    )
  return <Shell />
}

render(<App />, document.getElementById('app')!)
void start()
if ('serviceWorker' in navigator && import.meta.env.PROD) void navigator.serviceWorker.register('/sw.js')
