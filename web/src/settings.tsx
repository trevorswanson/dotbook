import type { ComponentChildren } from 'preact'
import { useCallback, useEffect, useState } from 'preact/hooks'
import { dayLabel, dayOf } from './core/dates'
import { SignInNeeded } from './core/sync'
import { look, setLook } from './look'
import { http, journal, say, signIn, signOut, syncer, syncState, today } from './state'
import { Choice, Sheet } from './ui'

const browser = () => {
  const ua = navigator.userAgent
  const name = /Edg\//.test(ua)
    ? 'Edge'
    : /Firefox/.test(ua)
      ? 'Firefox'
      : /Chrome/.test(ua)
        ? 'Chrome'
        : /Safari/.test(ua)
          ? 'Safari'
          : 'Browser'
  const on = /Android/.test(ua)
    ? 'Android'
    : /iPhone|iPad/.test(ua)
      ? 'iOS'
      : /Mac/.test(ua)
        ? 'Mac'
        : /Windows/.test(ua)
          ? 'Windows'
          : /Linux/.test(ua)
            ? 'Linux'
            : ''
  return on ? `${name} on ${on}` : name
}

export function SignIn({ again }: { again?: () => void }) {
  const [problem, setProblem] = useState('')
  const [busy, setBusy] = useState(false)
  return (
    <form
      class="signin"
      onSubmit={async (e) => {
        e.preventDefault()
        const f = new FormData(e.currentTarget)
        setBusy(true)
        setProblem('')
        try {
          await signIn(String(f.get('password')), String(f.get('device')))
          again?.()
        } catch (err) {
          const why = err instanceof Error ? err.message : ''
          setProblem(
            err instanceof SignInNeeded
              ? 'That password is not right.'
              : why === 'too_many_tries'
                ? 'Too many tries. Wait half a minute, then try again.'
                : 'The server did not answer. Check your connection and try again.',
          )
        }
        setBusy(false)
      }}
    >
      {!again && (
        <>
          <img src="/icon.svg" alt="" width={56} height={56} />
          <h1>Dotbook</h1>
        </>
      )}
      {again && <h2>Sign in again</h2>}
      <input type="text" name="username" value="dotbook" autocomplete="username" hidden readOnly />
      <label class="field">
        Password
        <input type="password" name="password" autocomplete="current-password" required autofocus />
      </label>
      <label class="field">
        Name this device
        <input name="device" defaultValue={browser()} maxLength={60} autocomplete="off" />
      </label>
      {problem && (
        <p class="late" role="alert">
          {problem}
        </p>
      )}
      <button type="submit" class="primary wide" disabled={busy}>
        {busy ? 'Signing in' : 'Sign in'}
      </button>
    </form>
  )
}

const STATES = {
  synced: 'Everything is on the server.',
  syncing: 'Syncing now.',
  offline: 'The server is out of reach. Changes are saved here and will be sent.',
  signin: 'This device needs to sign in again. Changes are saved here.',
  refused: 'The server refused a change. Update the server, then try again.',
}
interface Device {
  id: string
  name: string
  created: number
  seen: number
}

const Group = ({ title, note, children }: { title: string; note?: string; children: ComponentChildren }) => (
  <>
    <h2>{title}</h2>
    <div class="panel">{children}</div>
    {note && <p class="quiet note">{note}</p>}
  </>
)

/** One choice, picked at once. */
const Setting = <T extends string | number>({
  name,
  ...choice
}: {
  name: string
  value: T
  options: { v: T; text: string }[]
  onPick: (v: T) => void
}) => (
  <div class="setting">
    <p>{name}</p>
    <Choice label={name} {...choice} />
  </div>
)

export function SettingsPage() {
  const [devices, setDevices] = useState<{ devices: Device[]; this: string } | null>(null)
  const [server, setServer] = useState('')
  const [leaving, setLeaving] = useState(false)
  const load = useCallback(
    () =>
      http.call<{ devices: Device[]; this: string }>('GET', '/api/devices').then(setDevices, () => setDevices(null)),
    [],
  )
  useEffect(() => {
    void load()
    http.call<{ version: string }>('GET', '/api/me').then(
      (m) => setServer(m.version),
      () => {},
    )
  }, [syncState.value, load])
  const pending = journal.store.pending.size
  return (
    <section class="page settings">
      <header>
        <h1>Settings</h1>
      </header>
      <Group title="Sync">
        <div class="line">
          <p>
            {STATES[syncState.value]}
            {pending > 0 && ` ${pending} ${pending === 1 ? 'change' : 'changes'} waiting.`}
          </p>
          <button type="button" onClick={() => syncer.nudge()}>
            Sync now
          </button>
        </div>
      </Group>
      <Group title="Look" note="Only in this browser.">
        <Setting
          name="Theme"
          value={look.value.theme ?? ''}
          options={[
            { v: '', text: 'Auto' },
            { v: 'light', text: 'Light' },
            { v: 'dark', text: 'Dark' },
          ]}
          onPick={(v) => setLook({ theme: v || undefined })}
        />
        <Setting
          name="Text size"
          value={look.value.size ?? ''}
          options={[
            { v: 'small', text: 'Small' },
            { v: '', text: 'Normal' },
            { v: 'large', text: 'Large' },
          ]}
          onPick={(v) => setLook({ size: v || undefined })}
        />
        <Setting
          name="Paper"
          value={look.value.paper ?? ''}
          options={[
            { v: '', text: 'Dots' },
            { v: 'plain', text: 'Plain' },
          ]}
          onPick={(v) => setLook({ paper: v || undefined })}
        />
      </Group>
      <Group title="Journal" note="The same on all your devices.">
        <Setting
          name="Week starts on"
          value={journal.firstWeekday}
          options={[
            { v: 6, text: 'Saturday' },
            { v: 0, text: 'Sunday' },
            { v: 1, text: 'Monday' },
          ]}
          onPick={(v) => journal.setFirstWeekday(v)}
        />
        <Setting
          name="Times"
          value={journal.hours24 ? 24 : 12}
          options={[
            { v: 12, text: '3:30 PM' },
            { v: 24, text: '15:30' },
          ]}
          onPick={(v) => journal.setHours24(v === 24)}
        />
      </Group>
      <Group title="Devices">
        {devices ? (
          <ul class="devices">
            {devices.devices.map((d) => (
              <li key={d.id}>
                <span>
                  {d.name}
                  <small>
                    {d.id === devices.this
                      ? 'This device'
                      : `Last seen ${dayLabel(dayOf(new Date(d.seen)), today.value)}`}
                  </small>
                </span>
                {d.id !== devices.this && (
                  <button
                    type="button"
                    onClick={async () => {
                      try {
                        await http.call('DELETE', '/api/devices/' + d.id)
                        say(`${d.name} was signed out`)
                      } catch {
                        say('That did not work. Try again when you are online.')
                      }
                      void load()
                    }}
                  >
                    Sign out
                  </button>
                )}
              </li>
            ))}
          </ul>
        ) : (
          <p class="empty">Shown when the server is in reach.</p>
        )}
      </Group>
      <Group title="Your data">
        <div class="line">
          <p>A copy of the whole journal as a file.</p>
          <button
            type="button"
            aria-label="Download everything"
            onClick={async () => {
              try {
                const data = await http.call('GET', '/api/export')
                const a = document.createElement('a')
                a.href = URL.createObjectURL(new Blob([JSON.stringify(data, null, 1)], { type: 'application/json' }))
                a.download = `dotbook-${today.value}.json`
                a.click()
                setTimeout(() => URL.revokeObjectURL(a.href), 10000)
              } catch {
                say('The server is out of reach.')
              }
            }}
          >
            Download
          </button>
        </div>
      </Group>
      <button type="button" class="danger wide" onClick={() => setLeaving(true)}>
        Sign out of this browser
      </button>
      {server && <p class="quiet version">Server {server}</p>}
      {leaving && (
        <Sheet title="Sign out" onClose={() => setLeaving(false)}>
          <h2>Sign out of this browser?</h2>
          <p>
            {pending > 0
              ? `${pending} ${pending === 1 ? 'change has' : 'changes have'} not reached the server and will be lost.`
              : 'The copy in this browser is erased. The server keeps everything.'}
          </p>
          <div class="ends">
            <button type="button" onClick={() => setLeaving(false)}>
              Cancel
            </button>
            <button type="button" class="danger" onClick={() => void signOut()}>
              Sign out
            </button>
          </div>
        </Sheet>
      )}
    </section>
  )
}
