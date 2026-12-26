import type { ComponentChildren } from 'preact'
import { useEffect, useState } from 'preact/hooks'
import { SignInNeeded } from './core/sync'
import { account, changePassword, claim, go, http, OtherAccount, resetPassword, say, signIn, whoAmI } from './state'
import { Sheet } from './ui'

const SHORTEST = 10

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

const PROBLEMS: Record<string, string> = {
  too_many_tries: 'Too many tries. Wait half a minute, then try again.',
  claimed: 'This server already has its first account. Reload the page to sign in.',
  bad_login: 'Use letters, digits, dots, dashes or underscores for the username, and start with a letter or digit.',
  wrong_code: 'This link has been used or is more than an hour old. Make a new one.',
  unsafe_kdf: 'The server asked for a weak kind of sign-in, so nothing was sent.',
}
class Say extends Error {}

const problemOf = (e: unknown, wrong: string) => {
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
function Form({
  action,
  busy: doing,
  wrong = 'That password is not right.',
  send,
  children,
}: {
  action: string
  busy: string
  wrong?: string
  send: (value: (name: string) => string) => Promise<void>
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
    </form>
  )
}

const DeviceName = () => (
  <label class="field">
    Name this device
    <input name="device" defaultValue={browser()} maxLength={60} autocomplete="off" />
  </label>
)
const Username = ({ value, fixed }: { value?: string; fixed?: boolean }) => (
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
const Password = ({
  name = 'password',
  label = 'Password',
  fresh,
}: {
  name?: string
  label?: string
  fresh?: boolean
}) => (
  <label class="field">
    {label}
    <input
      type="password"
      name={name}
      autocomplete={fresh ? 'new-password' : 'current-password'}
      minLength={fresh ? SHORTEST : undefined}
      required
    />
  </label>
)
const NewPassword = () => (
  <>
    <Password name="fresh" label="New password" fresh />
    <p class="quiet note">
      At least {SHORTEST} characters. The server never sees it, so nobody can look it up for you.
    </p>
    <Password name="again" label="New password again" fresh />
  </>
)
const newPassword = (value: (name: string) => string) => {
  if (value('fresh') !== value('again')) throw new Say('The two new passwords are not the same.')
  return value('fresh')
}

const Logo = () => (
  <>
    <img src="/icon.svg" alt="" width={56} height={56} />
    <h1>Dotbook</h1>
  </>
)

/** Asks for what the server needs: a username and password, or first a name for the account that has none yet. */
export function SignIn({ again }: { again?: () => void }) {
  const [claimed, setClaimed] = useState<boolean | null>(null)
  const [lost, setLost] = useState(false)
  const ask = () => {
    setLost(false)
    http.call<{ claimed: boolean }>('GET', '/api/server').then(
      (s) => setClaimed(s.claimed),
      () => setLost(true),
    )
  }
  useEffect(ask, [])
  const known = account.value?.username
  if (claimed === null) {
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
  if (!claimed) return <Claim title={again ? undefined : <Logo />} done={again} />
  return (
    <Form
      action="Sign in"
      busy="Signing in"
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

/** Opened with the link that the server makes for someone who forgot their password. */
export function ResetPage() {
  const [code] = useState(() => location.hash.slice(1))
  const [username, setUsername] = useState<string | null>(null)
  const [problem, setProblem] = useState('')
  useEffect(() => {
    http.call<{ username: string }>('POST', '/api/reset/check', { code }).then(
      (r) => setUsername(r.username),
      (e) => setProblem(problemOf(e, PROBLEMS.wrong_code)),
    )
  }, [code])
  if (username === null)
    return (
      <div class="signin">
        <Logo />
        {problem && (
          <p class="late" role="alert">
            {problem}
          </p>
        )}
      </div>
    )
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
      <Username value={username} fixed />
      <NewPassword />
      <DeviceName />
    </Form>
  )
}

/** The account in the settings. */
export function AccountLine({ onChange }: { onChange: () => void }) {
  const [open, setOpen] = useState(false)
  useEffect(() => {
    void whoAmI()
  }, [])
  const me = account.value
  if (!me) return <p class="empty">Shown when the server is in reach.</p>
  const close = () => setOpen(false)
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
        <button type="button" onClick={() => setOpen(true)}>
          {me.username ? 'Change password' : 'Set up'}
        </button>
      </div>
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
