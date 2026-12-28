import { useCallback, useEffect, useState } from 'preact/hooks'
import { Form } from './account'
import { dayLabel, dayOf } from './core/dates'
import { Group } from './settings'
import { account, http, say, today } from './state'
import { Choice, Sheet } from './ui'

interface Person {
  id: string
  username: string
  email?: string
  admin: boolean
  disabled?: boolean
  /** When it is erased, after its owner deleted it. */
  leaves?: number
  seen: number
  /** On disk, with backups. */
  size: number
  /** How large the journal may get. 0 is no limit. */
  room: number
}
interface Invite {
  id: string
  note: string
  expires: number
}
interface Overview {
  open: boolean
  mail: boolean
  /** The name of the sign-in provider, or empty without one. */
  provider: string
  /** The group there that people have to be in, or empty without one. */
  providerGroup: string
  /** Without a group, whether new people who sign in there get an account. */
  providerJoins: boolean
  accounts: Person[]
  invites: Invite[]
}

const day = (ms: number) => dayLabel(dayOf(new Date(ms)), today.value)
const size = (bytes: number) =>
  bytes < 1e6 ? `${Math.max(1, Math.round(bytes / 1e3))} KB` : `${(bytes / 1e6).toFixed(bytes < 1e7 ? 1 : 0)} MB`
const about = (p: Person) =>
  [
    p.admin && 'Admin',
    p.leaves && `Deleted by its owner, erased on ${day(p.leaves)}`,
    p.disabled ? 'Turned off' : p.seen ? `Last used ${day(p.seen)}` : 'Not signed in anywhere',
    size(p.size),
    p.email,
  ]
    .filter(Boolean)
    .join(', ')

const MB = 1 << 20
const ROOM = [100 * MB, 1000 * MB, 0]

/** A link to pass on by hand. */
function PassOn({ title, note, url }: { title: string; note: string; url: string }) {
  return (
    <>
      <h2>{title}</h2>
      <p>{note}</p>
      <label class="field">
        Link
        <input readOnly value={url} onFocus={(e) => e.currentTarget.select()} />
      </label>
      <button
        type="button"
        class="primary wide"
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(url)
            say('The link was copied')
          } catch {
            say('Copying did not work. Select the link and copy it yourself.')
          }
        }}
      >
        Copy the link
      </button>
    </>
  )
}

/** For the admin: who has an account here, and who may get one. */
export function PeoplePage() {
  const [all, setAll] = useState<Overview | null>(null)
  const [lost, setLost] = useState(false)
  const [inviting, setInviting] = useState(false)
  const [link, setLink] = useState<{ title: string; note: string; url: string } | null>(null)
  const [person, setPerson] = useState<Person | null>(null)
  const load = useCallback(
    () =>
      http.call<Overview>('GET', '/api/admin').then(
        (o) => {
          setAll(o)
          setLost(false)
        },
        () => setLost(true),
      ),
    [],
  )
  useEffect(() => {
    void load()
  }, [load])
  const change = async (method: string, path: string, body: unknown, done: string) => {
    try {
      await http.call(method, '/api/admin/' + path, body)
      say(done)
    } catch {
      say('That did not work. Try again when the server is in reach.')
    }
    await load()
  }
  const close = () => {
    setInviting(false)
    setLink(null)
    setPerson(null)
  }
  return (
    <section class="page settings">
      <header>
        <h1>People</h1>
      </header>
      {!all && lost && (
        <p class="empty">
          {account.value?.admin === false
            ? 'Only the admin of this server can see this.'
            : 'Shown when the server is in reach.'}
        </p>
      )}
      {all && (
        <>
          <Group title="Accounts" note="Everyone has a journal of their own. Nobody can open another one's in the app.">
            <ul class="devices">
              {all.accounts.map((p) => (
                <li key={p.id}>
                  <span>
                    {p.username || 'No username yet'}
                    <small>{about(p)}</small>
                  </span>
                  {!p.admin && (
                    <button type="button" aria-label={`Manage ${p.username}`} onClick={() => setPerson(p)}>
                      Manage
                    </button>
                  )}
                </li>
              ))}
            </ul>
          </Group>
          <Group title="Invites">
            <div class="line">
              <p>A link that makes one account. It works for a week.</p>
              <button type="button" onClick={() => setInviting(true)}>
                Invite
              </button>
            </div>
            {all.invites.map((i) => (
              <div class="line" key={i.id}>
                <p>
                  {i.note || 'Invite'}
                  <small> until {day(i.expires)}</small>
                </p>
                <button
                  type="button"
                  aria-label={`Withdraw ${i.note || 'the invite'}`}
                  onClick={() => void change('DELETE', 'invites/' + i.id, undefined, 'The invite was withdrawn')}
                >
                  Withdraw
                </button>
              </div>
            ))}
          </Group>
          <Group
            title="Registration"
            note={
              all.mail
                ? 'New people confirm their email address first.'
                : 'Letting anyone join needs a mail server, to confirm their addresses. The README says how to set one up.'
            }
          >
            <div class="setting">
              <p>Who can make an account</p>
              {all.mail || all.open ? (
                <Choice
                  label="Who can make an account"
                  value={all.open ? 1 : 0}
                  options={[
                    { v: 0, text: 'Only invited people' },
                    { v: 1, text: 'Anyone' },
                  ]}
                  onPick={(v) =>
                    void change(
                      'POST',
                      'registration',
                      { open: v === 1 },
                      v ? 'Anyone can make an account now' : 'Only invited people can join now',
                    )
                  }
                />
              ) : (
                <p class="quiet">Only invited people</p>
              )}
            </div>
            {all.provider && (
              <div class="setting">
                <p>New people who sign in with {all.provider}</p>
                {all.providerGroup ? (
                  <p class="quiet">Get an account if they are in the group {all.providerGroup}</p>
                ) : (
                  <Choice
                    label={`New people who sign in with ${all.provider}`}
                    value={all.providerJoins ? 1 : 0}
                    options={[
                      { v: 0, text: 'Are turned away' },
                      { v: 1, text: 'Get an account' },
                    ]}
                    onPick={(v) =>
                      void change(
                        'POST',
                        'provider',
                        { on: v === 1 },
                        v
                          ? `Everyone who can sign in with ${all.provider} can join now`
                          : 'New people are turned away now',
                      )
                    }
                  />
                )}
              </div>
            )}
          </Group>
        </>
      )}
      {(inviting || link) && (
        <Sheet title="Invite" onClose={close}>
          {link ? (
            <PassOn {...link} />
          ) : (
            <Form
              action="Make a link"
              busy="Making"
              send={async (v) => {
                const out = await http.call<{ code: string }>('POST', '/api/admin/invites', { note: v('note') })
                setLink({
                  title: 'Send this link',
                  note: 'It makes one account and works for a week. It is only shown now.',
                  url: `${location.origin}/join#${out.code}`,
                })
                void load()
              }}
            >
              <h2>Invite someone</h2>
              <label class="field">
                Who is it for?
                <input name="note" maxLength={60} autocomplete="off" />
              </label>
              <p class="quiet note">Only you see this.</p>
            </Form>
          )}
        </Sheet>
      )}
      {person && !link && (
        <Sheet title={person.username} onClose={close}>
          <Manage
            person={person}
            close={close}
            change={change}
            reset={async () => {
              try {
                const out = await http.call<{ code: string }>('POST', `/api/admin/accounts/${person.id}/reset`, {})
                setLink({
                  title: `Send this link to ${person.username}`,
                  note: 'It lets whoever opens it choose a new password, once, within a day. All their devices are signed out then.',
                  url: `${location.origin}/reset#${out.code}`,
                })
              } catch {
                say('That did not work. Try again when the server is in reach.')
              }
            }}
          />
        </Sheet>
      )}
    </section>
  )
}

function Manage({
  person: p,
  close,
  change,
  reset,
}: {
  person: Person
  close: () => void
  change: (method: string, path: string, body: unknown, done: string) => Promise<void>
  reset: () => Promise<void>
}) {
  const [sure, setSure] = useState(false)
  const [room, setRoom] = useState(p.room)
  if (sure)
    return (
      <>
        <h2>Delete the account of {p.username}?</h2>
        <p>Their journal and its backups on this server are erased at once. This can't be undone.</p>
        <div class="ends">
          <button type="button" onClick={() => setSure(false)}>
            Cancel
          </button>
          <button
            type="button"
            class="danger"
            onClick={() => {
              close()
              void change('DELETE', 'accounts/' + p.id, undefined, `The account of ${p.username} was deleted`)
            }}
          >
            Delete
          </button>
        </div>
      </>
    )
  return (
    <>
      <h2>{p.username}</h2>
      <p class="quiet">{about(p)}</p>
      <div class="line">
        <p>A link to choose a new password, if they forgot theirs.</p>
        <button type="button" onClick={() => void reset()}>
          Make a link
        </button>
      </div>
      <div class="line">
        <p>
          {p.disabled
            ? 'This account is turned off. Turned on, its devices sync again.'
            : "Turned off, the account can't sign in or sync. Nothing is deleted."}
        </p>
        <button
          type="button"
          onClick={() => {
            close()
            void change(
              'POST',
              `accounts/${p.id}/disabled`,
              { disabled: !p.disabled },
              `The account of ${p.username} was turned ${p.disabled ? 'on' : 'off'}`,
            )
          }}
        >
          Turn {p.disabled ? 'on' : 'off'}
        </button>
      </div>
      <div class="setting">
        <p>How large the journal may get. A year of writing takes a few megabytes.</p>
        <Choice
          label="How large the journal may get"
          value={room}
          options={[
            ...(ROOM.includes(room) ? [] : [{ v: room, text: size(room) }]),
            ...ROOM.map((v) => ({ v, text: v ? `${v / MB} MB` : 'No limit' })),
          ]}
          onPick={(v) => {
            setRoom(v)
            void change('POST', `accounts/${p.id}/room`, { room: v }, 'The limit was changed')
          }}
        />
      </div>
      <div class="line">
        <p>Erase the account and its journal.</p>
        <button type="button" class="danger" onClick={() => setSure(true)}>
          Delete
        </button>
      </div>
    </>
  )
}
