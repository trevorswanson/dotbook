// Signing in with a passkey, and the list of them in the settings.
import { useCallback, useEffect, useState } from 'preact/hooks'
import { Alone, browser, Form, Logo, Password, problemOf, Say } from './account'
import { dayLabel, dayOf } from './core/dates'
import { openLock } from './core/lock'
import { canUse, finish, handOver, NotUsed } from './core/passkey'
import { account, addPasskey, http, letPasskeyOpen, say, signInWithPasskey, today } from './state'
import { Sheet } from './ui'

const wrong = (e: unknown) =>
  problemOf(
    e instanceof NotUsed ? new Say('No passkey was used. Try again, or use your password.') : e,
    'This server does not know that passkey. It may have been removed in Settings.',
  )

/** Next to the password, where the server has passkeys. origin is where they work. unlock is for a journal that is locked. */
export function WithPasskey({ origin, unlock, done }: { origin?: string; unlock?: boolean; done?: () => void }) {
  const [problem, setProblem] = useState('')
  const [busy, setBusy] = useState(false)
  if (!canUse(origin)) return null
  return (
    <>
      {problem && (
        <p class="late" role="alert">
          {problem}
        </p>
      )}
      <button
        type="button"
        class="wide"
        disabled={busy}
        onClick={async () => {
          setBusy(true)
          setProblem('')
          try {
            const opened = await signInWithPasskey(browser())
            if (unlock && !opened) throw new Say('That passkey can sign in, but was not allowed to open your journal.')
            done?.()
          } catch (e) {
            setProblem(wrong(e))
          }
          setBusy(false)
        }}
      >
        Use a passkey
      </button>
    </>
  )
}

interface Passkey {
  id: string
  name: string
  created: number
  seen: number
  opens: boolean
}

/** The part of the settings about them. */
export function PasskeyLines() {
  const [list, setList] = useState<{ passkeys: Passkey[]; origin: string } | null>(null)
  const [adding, setAdding] = useState(false)
  const [opening, setOpening] = useState<Passkey | null>(null)
  const me = account.value
  const load = useCallback(() => http.call<typeof list>('GET', '/api/passkeys').then(setList, () => {}), [])
  useEffect(() => void load(), [load, me?.sealed])
  if (!me?.username) return <p class="empty">Set up your account first.</p>
  if (!list) return <p class="empty">Shown when the server is in reach.</p>
  const able = canUse(list.origin)
  const own = me.password === false
  return (
    <>
      {list.passkeys.length > 0 && (
        <ul class="devices">
          {list.passkeys.map((p) => (
            <li key={p.id}>
              <span>
                {p.name}
                <small>
                  Last used {dayLabel(dayOf(new Date(p.seen)), today.value)}
                  {me.sealed && (p.opens ? ', opens your journal' : ', only signs in')}
                </small>
              </span>
              {me.sealed && !p.opens && able && (
                <button type="button" onClick={() => setOpening(p)}>
                  Let it open
                </button>
              )}
              <button
                type="button"
                aria-label={`Remove ${p.name}`}
                onClick={async () => {
                  try {
                    await http.call('DELETE', `/api/passkeys/${p.id}`)
                    say(`${p.name} does not sign in any more`)
                  } catch {
                    say('That did not work. Try again when you are online.')
                  }
                  void load()
                }}
              >
                Remove
              </button>
            </li>
          ))}
        </ul>
      )}
      <div class="line">
        <p>
          {!list.origin
            ? 'Passkeys need DOTBOOK_URL to be set on the server.'
            : able
              ? 'Sign in with your fingerprint, face or PIN instead of a password.'
              : `Open Dotbook at ${list.origin} in a browser that has passkeys to add one.`}
        </p>
        {able && (
          <button type="button" onClick={() => setAdding(true)}>
            Add a passkey
          </button>
        )}
      </div>
      {adding && (
        <Sheet title="Add a passkey" onClose={() => setAdding(false)}>
          <Form
            action="Continue"
            busy="Adding"
            send={async (v) => {
              const name = v('name').trim() || browser()
              try {
                const opens = await addPasskey(
                  name,
                  v('current'),
                  list.passkeys.map((p) => p.id),
                )
                say(
                  opens === false
                    ? `${name} signs in, but can't open your encrypted journal. That still takes your password.`
                    : `${name} was added`,
                )
              } catch (e) {
                if (e instanceof NotUsed) throw new Say('No passkey was made. Try again.')
                throw e
              } finally {
                void load()
              }
              setAdding(false)
            }}
          >
            <h2>Add a passkey</h2>
            <p>
              Your phone, browser or password manager keeps it. Whoever can unlock that can sign in as you
              {me.sealed ? ' and open your journal' : ''}.
            </p>
            {me.sealed && <p>You may be asked for it twice: once to make it, and once to let it open your journal.</p>}
            <input type="text" name="username" value={me.username} autocomplete="username" hidden readOnly />
            {(!own || me.sealed) && (
              <Password name="current" label={own ? 'The password that opens your journal' : 'Your password'} />
            )}
            <label class="field">
              Name
              <input name="name" defaultValue={browser()} maxLength={60} autocomplete="off" />
            </label>
          </Form>
        </Sheet>
      )}
      {opening && (
        <Sheet title="Let it open your journal" onClose={() => setOpening(null)}>
          <Form
            action="Continue"
            busy="Waiting"
            send={async (v) => {
              try {
                if (!(await letPasskeyOpen(opening.id, v('current'))))
                  throw new Say('This passkey can only sign in. Where it is kept decides that.')
              } catch (e) {
                if (e instanceof NotUsed) throw new Say('The passkey was not used. Try again.')
                throw e
              }
              say(`${opening.name} opens your journal now`)
              setOpening(null)
              void load()
            }}
          >
            <h2>Let {opening.name} open your journal</h2>
            <input type="text" name="username" value={me.username} autocomplete="username" hidden readOnly />
            <Password name="current" label="The password that opens your journal" />
          </Form>
        </Sheet>
      )}
    </>
  )
}

/** Opened by the Android app, which gets a link back with a ticket to sign in with. */
export function AppPasskeyPage() {
  const [sent] = useState(() => new URLSearchParams(location.hash.slice(1)))
  const [back, setBack] = useState('')
  const from = { challenge: sent.get('challenge') ?? '', site: sent.get('site') ?? '' }
  if (!canUse(location.origin)) return <Alone problem="This browser has no passkeys. Go back, and use your password." />
  if (back)
    return (
      <Alone>
        <p>
          <a href={back}>Go back to Dotbook</a>
        </p>
      </Alone>
    )
  return (
    <Form
      action="Use a passkey"
      busy="Waiting"
      send={async () => {
        try {
          const { out, secrets } = await finish<{ ticket: string; app: string }>(http, from, {})
          const q = new URLSearchParams({ ticket: out.ticket })
          const app = sent.get('key')
          if (out.lock && secrets && app)
            q.set('key', await handOver(app, await openLock(secrets.unlock, 'passkey', out.lock)))
          // The package makes sure that no other app gets this, even if it opens the same links.
          const to = `intent:/provider?${q}#Intent;scheme=${out.app};package=${out.app};end`
          setBack(to)
          location.href = to
        } catch (e) {
          if (e instanceof Error && e.message === 'too_late')
            throw new Say('That took too long. Go back to the app and try again.')
          throw new Say(wrong(e))
        }
      }}
    >
      <Logo />
      <h2>Sign in to the app</h2>
      <p>This signs in the Dotbook app on this phone. Only go on if you came here from it.</p>
    </Form>
  )
}
