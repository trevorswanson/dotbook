import type { ComponentChildren } from 'preact'
import { useCallback, useEffect, useState } from 'preact/hooks'
import { AccountLine } from './account'
import { dayLabel, dayOf, syncedLabel } from './core/dates'
import { EncryptionLines } from './encryption'
import { look, setLook } from './look'
import { PasskeyLines } from './passkeys'
import { hasKey, http, journal, say, signOut, syncedAt, syncer, syncState, today } from './state'
import { Choice, Sheet } from './ui'

/** The first line about sync. Up to date is only said after an exchange with the server that left nothing here to send. */
const standing = (pending: number) =>
  pending > 0
    ? `${pending} ${pending === 1 ? 'change' : 'changes'} waiting`
    : syncState.value === 'synced'
      ? 'Up to date'
      : syncState.value === 'syncing'
        ? 'Syncing now'
        : 'No changes waiting'

/** What keeps this browser from syncing. */
const REASONS = {
  synced: '',
  syncing: '',
  offline: 'The server is out of reach. Changes are saved here and will be sent.',
  signin: 'This device needs to sign in again. Changes are saved here.',
  refused: 'The server refused a change. Update the server, then try again.',
  full: 'Your journal has used up its room on the server. Changes are saved here. Ask whoever runs the server for more.',
  locked: 'Your journal is encrypted, and this browser needs your password to open it. Changes are saved here.',
  opened: 'Your journal on the server is not encrypted any more, so nothing is sent there. Changes are saved here.',
}
const WEEKDAYS = ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday']

/** Counts the minutes while it is on screen. */
function LastSynced() {
  const [now, setNow] = useState(Date.now())
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 10000)
    return () => clearInterval(timer)
  }, [])
  if (!syncedAt.value) return null
  return <small>{syncedLabel(syncedAt.value, now, journal.hours24)}</small>
}

interface Device {
  id: string
  name: string
  created: number
  seen: number
}

export const Group = ({ title, note, children }: { title: string; note?: string; children: ComponentChildren }) => (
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
            {standing(pending)}
            <LastSynced />
            {REASONS[syncState.value] && <small>{REASONS[syncState.value]}</small>}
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
          name="Spacing"
          value={look.value.rows ?? ''}
          options={[
            { v: '', text: 'Comfortable' },
            { v: 'compact', text: 'Compact' },
          ]}
          onPick={(v) => setLook({ rows: v || undefined })}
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
        <label class="setting pick">
          Week starts on
          <select value={journal.firstWeekday} onChange={(e) => journal.setFirstWeekday(Number(e.currentTarget.value))}>
            {WEEKDAYS.map((name, day) => (
              <option key={name} value={day}>
                {name}
              </option>
            ))}
          </select>
        </label>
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
      <Group title="Account">
        <AccountLine onChange={() => void load()} />
      </Group>
      <Group title="Passkeys">
        <PasskeyLines />
      </Group>
      <Group title="Encryption">
        <EncryptionLines />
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
                const data = hasKey.value ? journal.export() : await http.call('GET', '/api/export')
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
