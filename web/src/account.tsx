import type { ComponentChildren } from 'preact'
import { useEffect, useState } from 'preact/hooks'
import type { Account } from './core/account'
import { dayLabel, dayOf } from './core/dates'
import { SignInNeeded } from './core/sync'
import { WithPasskey } from './passkeys'
import {
  account,
  changePassword,
  claim,
  deleteAccount,
  eraseNow,
  go,
  http,
  left,
  OtherAccount,
  resetPassword,
  say,
  setEmail,
  signIn,
  stay,
  today,
  toProvider,
  unlinkProvider,
  whoAmI,
} from './state'
import { Link, Sheet } from './ui'

const SHORTEST = 10

export const browser = () => {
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

export const PROBLEMS: Record<string, string> = {
  too_many_tries: 'Too many tries. Wait half a minute, then try again.',
  claimed: 'This server already has its first account. Reload the page to sign in.',
  bad_login: 'Use letters, digits, dots, dashes or underscores for the username, and start with a letter or digit.',
  wrong_code: 'This link has been used or is more than an hour old. Make a new one.',
  taken: 'That is already in use here. Choose another one.',
  leaving: 'You deleted this account.',
  too_late: 'That took too long. Sign in again.',
  disabled: 'This account is turned off. Ask whoever runs this server.',
  no_address: 'Passkeys need DOTBOOK_URL to be set on the server.',
  wrong_passkey: 'This server could not use that passkey.',
  bad_email: 'That does not look like an email address.',
  no_mail: "This server can't send email. Ask whoever runs it for a link.",
  mail_failed: 'The mail could not be sent. The reason is in the log of the server.',
  registration_off: 'This server does not take new accounts right now. Ask whoever runs it for an invite.',
  no_provider: 'This server has no other way to sign in than a password.',
  provider_failed: 'The sign-in service did not answer. Try again later, or sign in with your password.',
  provider_no_account:
    'Nobody here is linked to that sign-in. If you have an account, sign in with your password and link it in Settings. If not, ask whoever runs this server.',
  mistyped: 'A recovery code has 28 letters and digits. Look for one that is missing or wrong.',
  wrong_lock: 'The server sent a key that does not open with that. Tell whoever runs it.',
  behind: 'The journal kept changing meanwhile. Try again in a moment.',
  shelved: 'You did this less than 30 days ago. Only one old journal can be kept.',
  moved: 'Another device did the same at this moment. Reload the page.',
  unsafe_kdf: 'The server asked for a weak kind of sign-in, so nothing was sent.',
}
export class Say extends Error {}

export const problemOf = (e: unknown, wrong: string) => {
  if (e instanceof Say) return e.message
  if (e instanceof OtherAccount)
    return `This browser has the journal of ${e.username || 'another account'}. Sign out in Settings before you use another account here.`
  const why = e instanceof Error ? e.message : ''
  return (
    PROBLEMS[why] ??
    (e instanceof SignInNeeded ? wrong : 'The server did not answer. Check your connection and try again.')
  )
}

/** A form that says what went wrong, and can't be sent twice at once. */
export function Form({
  action,
  busy: doing,
  wrong = 'That password is not right.',
  send,
  after,
  children,
}: {
  action: string
  busy: string
  wrong?: string
  send: (value: (name: string) => string) => Promise<void>
  after?: ComponentChildren
  children: ComponentChildren
}) {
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
          await send((name) => String(f.get(name) ?? ''))
        } catch (err) {
          setProblem(problemOf(err, wrong))
        }
        setBusy(false)
      }}
    >
      {children}
      {problem && (
        <p class="late" role="alert">
          {problem}
        </p>
      )}
      <button type="submit" class="primary wide" disabled={busy}>
        {busy ? doing : action}
      </button>
      {after}
    </form>
  )
}

export const DeviceName = () => (
  <label class="field">
    Name this device
    <input name="device" defaultValue={browser()} maxLength={60} autocomplete="off" />
  </label>
)
export const Username = ({ value, fixed }: { value?: string; fixed?: boolean }) => (
  <label class="field">
    Username
    <input
      name="username"
      defaultValue={value}
      readOnly={fixed}
      required
      maxLength={32}
      autocomplete="username"
      autocapitalize="none"
      spellcheck={false}
    />
  </label>
)
export const Email = ({ value, needed }: { value?: string; needed?: boolean }) => (
  <label class="field">
    Email address
    <input type="email" name="email" defaultValue={value} required={needed} maxLength={254} autocomplete="email" />
  </label>
)
export const Password = ({
  name = 'password',
  label = 'Password',
  fresh,
  least = SHORTEST,
}: {
  name?: string
  label?: string
  fresh?: boolean
  least?: number
}) => (
  <label class="field">
    {label}
    <input
      type="password"
      name={name}
      autocomplete={fresh ? 'new-password' : 'current-password'}
      minLength={fresh ? least : undefined}
      required
    />
  </label>
)
export const NewPassword = ({ least = SHORTEST }: { least?: number }) => (
  <>
    <Password name="fresh" label="New password" fresh least={least} />
    <p class="quiet note">At least {least} characters. The server never sees it, so nobody can look it up for you.</p>
    <Password name="again" label="New password again" fresh least={least} />
  </>
)
export const newPassword = (value: (name: string) => string) => {
  if (value('fresh') !== value('again')) throw new Say('The two new passwords are not the same.')
  return value('fresh')
}

export const Logo = () => (
  <>
    <img src="/icon.svg" alt="" width={56} height={56} />
    <h1>Dotbook</h1>
  </>
)

export interface Server {
  claimed: boolean
  /** Whether anyone may make an account. */
  open: boolean
  /** Whether it can send mail. */
  mail: boolean
  /** The name of the sign-in provider, or empty without one. */
  provider: string
  /** The address where passkeys work, once someone has one. */
  passkeys?: string
}

/** Goes to the page of the sign-in provider. */
function WithProvider({ name }: { name: string }) {
  const [problem, setProblem] = useState('')
  const [busy, setBusy] = useState(false)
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
            await toProvider()
          } catch (e) {
            setProblem(problemOf(e, ''))
          }
          setBusy(false)
        }}
      >
        Sign in with {name}
      </button>
    </>
  )
}

/** Asks for what the server needs: a username and password, or first a name for the account that has none yet. */
export function SignIn({ again }: { again?: () => void }) {
  const [server, setServer] = useState<Server | null>(null)
  const [lost, setLost] = useState(false)
  const ask = () => {
    setLost(false)
    http.call<Server>('GET', '/api/server').then(setServer, () => setLost(true))
  }
  useEffect(ask, [])
  const known = account.value?.username
  if (!server) {
    return (
      <div class="signin">
        {!again && <Logo />}
        {lost && (
          <>
            <p class="late" role="alert">
              The server did not answer. Check your connection and try again.
            </p>
            <button type="button" class="wide" onClick={ask}>
              Try again
            </button>
          </>
        )}
      </div>
    )
  }
  if (!server.claimed) return <Claim title={again ? undefined : <Logo />} done={again} />
  if (server.provider && account.value?.password === false)
    return (
      <div class="signin">
        {again ? <h2>Sign in again</h2> : <Logo />}
        <WithProvider name={server.provider} />
        <WithPasskey origin={server.passkeys} done={again} />
      </div>
    )
  return (
    <Form
      action="Sign in"
      busy="Signing in"
      after={
        <>
          <WithPasskey origin={server.passkeys} done={again} />
          {server.provider && <WithProvider name={server.provider} />}
          <p class="ways">
            <Link to="/forgot">Forgot your password?</Link>
            {server.open && !again && <Link to="/register">Create an account</Link>}
          </p>
        </>
      }
      wrong="That username or password is not right."
      send={async (v) => {
        await signIn(v('username'), v('password'), v('device'))
        again?.()
      }}
    >
      {again ? <h2>Sign in again</h2> : <Logo />}
      <Username value={known} fixed={!!known} />
      <Password />
      <DeviceName />
    </Form>
  )
}

/** Gives the first account its name and password. */
function Claim({ title, done }: { title?: ComponentChildren; done?: () => void }) {
  return (
    <Form
      action="Set up the account"
      busy="Setting up"
      wrong="That is not the server's password."
      send={async (v) => {
        const password = newPassword(v)
        if (password === v('server')) throw new Say("Choose another password than the server's.")
        await claim(v('server'), v('username'), password, v('device') || browser())
        done?.()
      }}
    >
      {title}
      <h2>Set up your account</h2>
      <p>
        Choose the username and password you will sign in with from now on. The journal and devices on this server stay
        as they are.
      </p>
      <label class="field">
        Server password
        <input type="password" name="server" autocomplete="off" required />
      </label>
      <p class="quiet note">The one from DOTBOOK_PASSWORD. It is needed only this once.</p>
      <Username value={account.value?.username} />
      <NewPassword />
      {title && <DeviceName />}
    </Form>
  )
}

/** A page with nothing to fill in. Empty while it waits for the server. */
export const Alone = ({ problem, children }: { problem?: string; children?: ComponentChildren }) => (
  <div class="signin">
    <Logo />
    {problem && (
      <p class="late" role="alert">
        {problem}
      </p>
    )}
    {children}
    {(problem || children) && (
      <p class="ways">
        <Link to="/">Open Dotbook</Link>
      </p>
    )}
  </div>
)

/** Instead of signing in to an account that was deleted. */
export function LeftPage() {
  const [sure, setSure] = useState(false)
  const [erased, setErased] = useState(false)
  const found = left.value
  if (!found) return null
  const back = () => {
    go('/', true)
    left.value = null
  }
  if (erased)
    return (
      <div class="signin">
        <Logo />
        <p>Your account was erased.</p>
        <button type="button" class="wide" onClick={back}>
          Open Dotbook
        </button>
      </div>
    )
  if (sure)
    return (
      <Form
        key="erase"
        action="Erase it now"
        busy="Erasing"
        wrong={PROBLEMS.too_late}
        send={async () => {
          await eraseNow(found.to)
          setErased(true)
        }}
        after={
          <button type="button" class="wide" onClick={() => setSure(false)}>
            Back
          </button>
        }
      >
        <h2>Erase it now?</h2>
        <p>The account and its journal go from the server, and from this browser. This can't be undone.</p>
      </Form>
    )
  return (
    <Form
      key="stay"
      action="Restore my account"
      busy="Restoring"
      wrong={PROBLEMS.too_late}
      send={async () => {
        await stay(found.to, found.device)
        go('/', true)
      }}
      after={
        <>
          <button type="button" class="wide" onClick={() => setSure(true)}>
            Erase it now
          </button>
          <button type="button" class="wide" onClick={back}>
            Not now
          </button>
        </>
      }
    >
      <h2>You deleted this account</h2>
      <p>
        It is erased on {dayLabel(dayOf(new Date(found.to.until)), today.value)}. Until then you can have it back, with
        everything in it.
      </p>
    </Form>
  )
}

/** Opened with the link that the server makes for someone who forgot their password. */
export function ResetPage() {
  const [code] = useState(() => location.hash.slice(1))
  const [username, setUsername] = useState<string | null>(null)
  const [sealed, setSealed] = useState(false)
  const [problem, setProblem] = useState('')
  useEffect(() => {
    http.call<{ username: string; sealed: boolean }>('POST', '/api/reset/check', { code }).then(
      (r) => {
        setUsername(r.username)
        setSealed(r.sealed)
      },
      (e) => setProblem(problemOf(e, PROBLEMS.wrong_code)),
    )
  }, [code])
  if (username === null) return <Alone problem={problem} />
  return (
    <Form
      action="Save the password"
      busy="Saving"
      wrong={PROBLEMS.wrong_code}
      send={async (v) => {
        await resetPassword(code, username, newPassword(v), v('device'))
        go('/', true)
      }}
    >
      <Logo />
      <h2>Choose a new password</h2>
      <p>This signs out all your devices. What they haven't sent yet stays on them until you sign in there again.</p>
      {sealed && (
        <p>
          <strong>Your journal is encrypted, and a new password alone does not open it.</strong> You also need the
          password from before or your recovery code. <Link to="/recover">With the code</Link> you don't need this link.
        </p>
      )}
      <Username value={username} fixed />
      <NewPassword />
      <DeviceName />
    </Form>
  )
}

/** The account in the settings. */
export function AccountLine({ onChange }: { onChange: () => void }) {
  const [open, setOpen] = useState(false)
  const [mailing, setMailing] = useState(false)
  const [linking, setLinking] = useState(false)
  const [leaving, setLeaving] = useState(false)
  const [server, setServer] = useState<Server | null>(null)
  useEffect(() => {
    void whoAmI()
    http.call<Server>('GET', '/api/server').then(setServer, () => {})
  }, [])
  const me = account.value
  if (!me) return <p class="empty">Shown when the server is in reach.</p>
  const close = () => setOpen(false)
  const password = me.password !== false
  const provider = server?.provider || 'single sign-on'
  return (
    <>
      <div class="line">
        <p>
          {me.username ? (
            <>
              Signed in as <strong>{me.username}</strong>.
            </>
          ) : (
            "Your journal has no username yet. Everyone signs in with the server's password."
          )}
        </p>
        {password && (
          <button type="button" onClick={() => setOpen(true)}>
            {me.username ? 'Change password' : 'Set up'}
          </button>
        )}
      </div>
      {!password && <p class="quiet note">You sign in with {provider}, and have no password here.</p>}
      {me.username && password && (server?.provider || me.linked) && (
        <div class="line">
          <p>
            {me.linked
              ? `You can sign in with ${provider} or with your password.`
              : `Link your account to sign in with ${provider} too.`}
          </p>
          {me.linked ? (
            <button
              type="button"
              onClick={() =>
                unlinkProvider().then(
                  () => say('Only your password works now'),
                  () => say('That did not work. Try again when the server is in reach.'),
                )
              }
            >
              Unlink
            </button>
          ) : (
            <button type="button" onClick={() => setLinking(true)}>
              Link
            </button>
          )}
        </div>
      )}
      {linking && (
        <Sheet title="Link" onClose={() => setLinking(false)}>
          <Form
            action="Continue"
            busy="Opening"
            send={(v) => toProvider({ username: me.username, current: v('current') })}
          >
            <h2>Sign in with {provider}</h2>
            <p>Whoever can sign in there as you can then open your journal here.</p>
            <input type="text" name="username" value={me.username} autocomplete="username" hidden readOnly />
            <Password name="current" label="Current password" />
          </Form>
        </Sheet>
      )}
      {me.username && password && (server?.mail || me.email) && (
        <div class="line">
          <p>
            {me.email ? (
              <>
                Links for a forgotten password go to <strong>{me.email}</strong>.
              </>
            ) : (
              'Add an email address, so that you can choose a new password if you forget this one.'
            )}
          </p>
          <button type="button" onClick={() => setMailing(true)}>
            {me.email ? 'Change email' : 'Add email'}
          </button>
        </div>
      )}
      {me.username && me.admin && (
        <div class="line">
          <p>Invite people, and manage who has an account on this server.</p>
          <button type="button" onClick={() => go('/people')}>
            People
          </button>
        </div>
      )}
      {me.username && me.admin && (
        <p class="quiet note">You are the admin of this server, so your account can't be deleted.</p>
      )}
      {me.username && !me.admin && (
        <div class="line">
          <p>Delete your account on this server.</p>
          <button type="button" class="danger" onClick={() => setLeaving(true)}>
            Delete account
          </button>
        </div>
      )}
      {leaving && (
        <Sheet title="Delete account" onClose={() => setLeaving(false)}>
          <Form action="Delete account" busy="Deleting" send={(v) => deleteAccount(v('current'))}>
            <h2>Delete your account?</h2>
            <p>
              All your devices stop syncing at once, and the journal in this browser is erased. For 14 days you can take
              it back by signing in. Then the server erases the account and its journal.
            </p>
            <p>
              To keep a copy, download it first, under Your data. The Android app can also keep the journal on the
              phone.
            </p>
            <input type="text" name="username" value={me.username} autocomplete="username" hidden readOnly />
            {password && <Password name="current" label="Your password" />}
          </Form>
        </Sheet>
      )}
      {mailing && (
        <Sheet title="Email" onClose={() => setMailing(false)}>
          <ChangeEmail me={me} done={() => setMailing(false)} />
        </Sheet>
      )}
      {open && (
        <Sheet title={me.username ? 'Change password' : 'Set up your account'} onClose={close}>
          {me.username ? (
            <ChangePassword
              username={me.username}
              done={() => {
                close()
                onChange()
              }}
            />
          ) : (
            <Claim
              done={() => {
                close()
                say('Your account is set up')
              }}
            />
          )}
        </Sheet>
      )}
    </>
  )
}

function ChangePassword({ username, done }: { username: string; done: () => void }) {
  return (
    <Form
      action="Change password"
      busy="Changing"
      wrong="Your current password is not right."
      send={async (v) => {
        const keep = !!v('keep')
        await changePassword(username, v('current'), newPassword(v), keep)
        done()
        say(keep ? 'Your password was changed' : 'Your password was changed, and your other devices were signed out')
      }}
    >
      <h2>Change password</h2>
      <input type="text" name="username" value={username} autocomplete="username" hidden readOnly />
      <Password name="current" label="Current password" />
      <NewPassword />
      <label class="tickbox">
        <input type="checkbox" name="keep" />
        Keep my other devices signed in
      </label>
    </Form>
  )
}

function ChangeEmail({ me, done }: { me: Account; done: () => void }) {
  return (
    <Form
      action="Save"
      busy="Saving"
      send={async (v) => {
        const email = v('email').trim()
        await setEmail(me.username, v('current'), email)
        done()
        say(email ? `Open the link that was sent to ${email}` : 'Your email address was removed')
        void whoAmI()
      }}
    >
      <h2>Email address</h2>
      <p>
        Whoever can read mail there can choose a new password for you. Leave it empty to have no address
        {me.email ? ' any more' : ''}.
      </p>
      <input type="text" name="username" value={me.username} autocomplete="username" hidden readOnly />
      <Email value={me.email} />
      <Password name="current" label="Current password" />
    </Form>
  )
}
