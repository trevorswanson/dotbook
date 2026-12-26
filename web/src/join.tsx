import { useEffect, useState } from 'preact/hooks'
import {
  Alone,
  browser,
  DeviceName,
  Email,
  Form,
  Logo,
  NewPassword,
  newPassword,
  PROBLEMS,
  problemOf,
  Username,
} from './account'
import { account, deviceId, fromProvider, go, http, join, say, whoAmI } from './state'
import { Link } from './ui'

const back = (
  <p class="ways">
    <Link to="/">Back to sign in</Link>
  </p>
)

/** For someone who encrypted their journal. */
const withCode = (
  <p>
    Did you encrypt your journal? Then <Link to="/recover">use your recovery code</Link>.
  </p>
)

/** Mails a link to someone who can't sign in. */
export function ForgotPage() {
  const [mail, setMail] = useState<boolean | null>(null)
  const [sent, setSent] = useState(false)
  const [problem, setProblem] = useState('')
  useEffect(() => {
    http.call<{ mail: boolean }>('GET', '/api/server').then(
      (s) => setMail(s.mail),
      (e) => setProblem(problemOf(e, '')),
    )
  }, [])
  if (mail === null) return <Alone problem={problem} />
  if (!mail)
    return (
      <Alone>
        <h2>Forgot your password?</h2>
        <p>Ask whoever runs this server for a link to choose a new one. They can make it under Settings, People.</p>
        <p>If that is you, run this where the server runs, with your own username:</p>
        <pre>docker exec dotbook /dotbook reset username</pre>
        {withCode}
      </Alone>
    )
  if (sent)
    return (
      <Alone>
        <h2>Look in your mail</h2>
        <p>
          If that account has an email address, a link is on its way there. It works for an hour. If nothing comes, ask
          whoever runs this server for a link.
        </p>
      </Alone>
    )
  return (
    <Form
      action="Send a link"
      busy="Sending"
      send={async (v) => {
        await http.call('POST', '/api/forgot', { name: v('username') })
        setSent(true)
      }}
      after={back}
    >
      <Logo />
      <h2>Forgot your password?</h2>
      <p>You get a link to choose a new one, if your account has an email address.</p>
      {withCode}
      <label class="field">
        Username or email address
        <input
          name="username"
          defaultValue={account.value?.username}
          required
          maxLength={254}
          autocomplete="username"
          autocapitalize="none"
          spellcheck={false}
        />
      </label>
    </Form>
  )
}

/** Where registration is open, an account starts with an email address. */
export function RegisterPage() {
  const [sent, setSent] = useState('')
  if (sent)
    return (
      <Alone>
        <h2>Look in your mail</h2>
        <p>A link to finish your account is on its way to {sent}. It works for an hour.</p>
      </Alone>
    )
  return (
    <Form
      action="Send a link"
      busy="Sending"
      send={async (v) => {
        await http.call('POST', '/api/register', { email: v('email') })
        setSent(v('email'))
      }}
      after={back}
    >
      <Logo />
      <h2>Create an account</h2>
      <p>You get a link to choose your username and password.</p>
      <Email needed />
    </Form>
  )
}

/** Opened with an invite. */
export function JoinPage() {
  const [code] = useState(() => location.hash.slice(1))
  const [email, setEmail] = useState<string | null>(null)
  const [problem, setProblem] = useState('')
  useEffect(() => {
    http.call<{ email: string }>('POST', '/api/join/check', { code }).then(
      (i) => setEmail(i.email),
      (e) => setProblem(problemOf(e, 'This invite has been used, withdrawn or is too old. Ask for a new one.')),
    )
  }, [code])
  if (email === null) return <Alone problem={problem} />
  if (deviceId())
    return (
      <Alone
        problem={`This browser has the journal of ${account.value?.username || 'another account'}. Open the invite in a private window or another browser, or sign out in Settings first.`}
      />
    )
  return (
    <Form
      action="Create the account"
      busy="Creating"
      wrong={PROBLEMS.wrong_code}
      send={async (v) => {
        await join(code, v('username'), newPassword(v), v('device'))
        go('/', true)
      }}
    >
      <Logo />
      <h2>Create your account</h2>
      <p>You get a journal of your own on this server.{email && ` Your email address is ${email}.`}</p>
      <Username />
      <NewPassword />
      <DeviceName />
    </Form>
  )
}

const FROM_PROVIDER: Record<string, string> = {
  denied: 'The sign-in service did not let you in.',
  group: 'Your account there is not in the group that can use this server. Ask whoever runs it.',
  failed: 'The sign-in service gave an answer that this server could not use. The reason is in the log of the server.',
}
const TOO_LATE = 'That took too long, or was started in another browser. Sign in again.'

/** Where the page of the sign-in provider sends people back to. */
export function ProviderPage() {
  const [sent] = useState(() => new URLSearchParams(location.hash.slice(1)))
  const ticket = sent.get('ticket') ?? ''
  const [suggestion, setSuggestion] = useState<string | null>(null)
  const [problem, setProblem] = useState(ticket ? '' : (FROM_PROVIDER[sent.get('error') ?? ''] ?? TOO_LATE))
  useEffect(() => {
    if (!ticket) return
    fromProvider(ticket, browser()).then(
      (r) => {
        if (r.suggestion !== undefined) return setSuggestion(r.suggestion)
        go(r.linked ? '/settings' : '/', true)
        if (r.linked) say('Your account is linked')
      },
      (e) => setProblem(problemOf(e, TOO_LATE)),
    )
  }, [ticket])
  if (suggestion === null) return <Alone problem={problem} />
  if (deviceId())
    return (
      <Alone
        problem={`There is no account for that sign-in yet, and this browser has the journal of ${account.value?.username || 'another account'}. To link the two, use Settings.`}
      />
    )
  return (
    <Form
      action="Create the account"
      busy="Creating"
      wrong={TOO_LATE}
      send={async (v) => {
        await fromProvider(ticket, v('device'), v('username'))
        go('/', true)
      }}
      after={back}
    >
      <Logo />
      <h2>Create your account</h2>
      <p>You are new here. You get a journal of your own on this server.</p>
      <Username value={suggestion} />
      <DeviceName />
    </Form>
  )
}

/** Opened with the link that was sent to a new email address. */
export function EmailPage() {
  const [code] = useState(() => location.hash.slice(1))
  const [email, setEmail] = useState('')
  const [problem, setProblem] = useState('')
  useEffect(() => {
    http.call<{ email: string }>('POST', '/api/email/confirm', { code }).then(
      (r) => {
        setEmail(r.email)
        if (deviceId()) void whoAmI()
      },
      (e) => setProblem(problemOf(e, PROBLEMS.wrong_code)),
    )
  }, [code])
  return <Alone problem={problem}>{email && <p>{email} is now the address of your account.</p>}</Alone>
}
