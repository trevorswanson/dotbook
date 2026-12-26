// Turning encryption on and off, and opening an encrypted journal on a new device.
import { useEffect, useState } from 'preact/hooks'
import {
  Alone,
  DeviceName,
  Form,
  Logo,
  NewPassword,
  newPassword,
  Password,
  problemOf,
  Say,
  type Server,
  Username,
} from './account'
import { cleanCode, newRecoveryCode } from './core/lock'
import { WithPasskey } from './passkeys'
import {
  account,
  bringBack,
  changeJournalPassword,
  changeRecovery,
  checkPassword,
  decrypt,
  dropKey,
  encrypt,
  go,
  hasKey,
  howToUnlock,
  http,
  recover,
  say,
  startAgain,
  unlock,
} from './state'
import { Link, Sheet } from './ui'

const able = () => !!globalThis.crypto?.subtle
const NOT_HERE = 'Browsers only encrypt on pages that were opened over HTTPS. Open Dotbook at its https address first.'

const LEAST = 14
/** Whoever has a copy of the server's files can try passwords for as long as they like. */
const tooWeak = (password: string) =>
  password.length < LEAST || new Set(password).size < 7
    ? `This password is too easy to guess for encryption. Use at least ${LEAST} characters, such as four or five random words.`
    : ''

const Code = ({ label = 'Recovery code' }: { label?: string }) => (
  <label class="field">
    {label}
    <input name="code" required autocomplete="off" autocapitalize="characters" spellcheck={false} class="code" />
  </label>
)

/** Shows a new code, and then asks for a part of it, to be sure that it was written down. */
function WriteDown({
  code,
  action,
  busy,
  done,
}: {
  code: string
  action: string
  busy: string
  done: () => Promise<void>
}) {
  const [asking, setAsking] = useState(false)
  if (!asking)
    return (
      <div class="signin">
        <h2>Your recovery code</h2>
        <p>
          Write it down or save it in a password manager. It opens your journal if you forget your password. It is shown
          only this once.
        </p>
        <pre class="code">{code}</pre>
        <button
          type="button"
          class="wide"
          onClick={() =>
            navigator.clipboard.writeText(code).then(
              () => say('Copied'),
              () => say('This browser did not allow copying'),
            )
          }
        >
          Copy
        </button>
        <button type="button" class="primary wide" onClick={() => setAsking(true)}>
          I have saved it
        </button>
      </div>
    )
  return (
    <Form
      action={action}
      busy={busy}
      send={async (v) => {
        if (cleanCode(v('code')) !== cleanCode(code).slice(-8))
          throw new Say('That is not the end of your code. Go back and look at it again.')
        await done()
      }}
      after={
        <button type="button" class="wide" onClick={() => setAsking(false)}>
          Show the code again
        </button>
      }
    >
      <h2>Check your code</h2>
      <Code label="The last 8 characters of your recovery code" />
    </Form>
  )
}

const Hidden = () => (
  <input type="text" name="username" value={account.value?.username} autocomplete="username" hidden readOnly />
)

const NewKey = ({ done }: { done: () => void }) => <TurnOn done={done} again />

function TurnOn({ done, again }: { done: () => void; again?: boolean }) {
  const [password, setPassword] = useState('')
  const [code] = useState(newRecoveryCode)
  const own = account.value?.password === false && !again
  if (password)
    return (
      <WriteDown
        code={code}
        action={again ? 'Replace the key' : 'Encrypt my journal'}
        busy="Encrypting"
        done={async () => {
          await encrypt(password, code)
          done()
          say(again ? 'Your journal has a new key' : 'Your journal is encrypted')
        }}
      />
    )
  return (
    <Form
      action="Continue"
      busy="Checking"
      send={async (v) => {
        const p = own ? newPassword(v) : v('current')
        const weak = tooWeak(p)
        if (!own) await checkPassword(p, again)
        if (weak) throw new Say(own ? weak : `${weak} Change it in Settings first.`)
        setPassword(p)
      }}
    >
      {again ? <AboutNewKey /> : <AboutEncryption />}
      <Hidden />
      {own ? (
        <>
          <p>Choose a password for the journal. You keep signing in as you do now.</p>
          <NewPassword least={LEAST} />
        </>
      ) : (
        <Password name="current" label={account.value?.password === false ? OPENS : 'Your password'} />
      )}
    </Form>
  )
}

const OPENS = 'The password that opens your journal'

const AboutNewKey = () => (
  <>
    <h2>Replace the key</h2>
    <p>
      Do this if someone has a device of yours that was unlocked. Sign it out under Devices first. It keeps what it has,
      but can't read anything new.
    </p>
    <p>It also helps if you chose a new password and forgot the one from before, which still opens your journal.</p>
    <p>
      You get a new recovery code, and your other devices ask for your password again. Passkeys only sign in after this,
      until you let them open the journal again.
    </p>
  </>
)

const AboutEncryption = () => (
  <>
    <h2>Encrypt your journal</h2>
    <p>
      Your devices then encrypt everything before they send it, and the server can't read it. It still sees how many
      entries there are and when they change.
    </p>
    <p>
      <strong>Nobody can get it back for you.</strong> If you lose your password, your recovery code and every device
      that is unlocked, the journal is gone for good.
    </p>
    <ul class="points">
      <li>Your other devices ask for your password once. Update their app first.</li>
      <li>The server deletes its readable copies. It can't delete backups that you made elsewhere.</li>
      {account.value?.admin && <li>The Markdown files for Obsidian are removed, and not written any more.</li>}
    </ul>
  </>
)

const TurnOff = ({ done }: { done: () => void }) => (
  <Form
    action="Turn off encryption"
    busy="Decrypting"
    send={async (v) => {
      await decrypt(v('current'))
      done()
      say('Your journal is not encrypted any more')
    }}
  >
    <h2>Turn off encryption?</h2>
    <p>Whoever runs the server can read your journal again. Your other devices ask before they go on without it.</p>
    <Hidden />
    <Password name="current" label="The password that opens your journal" />
  </Form>
)

function NewCode({ done }: { done: () => void }) {
  const [password, setPassword] = useState('')
  const [code] = useState(newRecoveryCode)
  if (password)
    return (
      <WriteDown
        code={code}
        action="Use this code"
        busy="Saving"
        done={async () => {
          await changeRecovery(password, code)
          done()
          say('Your old recovery code does not work any more')
        }}
      />
    )
  return (
    <Form
      action="Continue"
      busy="Checking"
      send={async (v) => {
        await checkPassword(v('current'))
        setPassword(v('current'))
      }}
    >
      <h2>New recovery code</h2>
      <p>The old one works until you have saved the new one.</p>
      <Hidden />
      <Password name="current" label="The password that opens your journal" />
    </Form>
  )
}

const NewJournalPassword = ({ done }: { done: () => void }) => (
  <Form
    action="Change password"
    busy="Changing"
    send={async (v) => {
      const p = newPassword(v)
      if (tooWeak(p)) throw new Say(tooWeak(p))
      await changeJournalPassword(v('current'), p)
      done()
      say('Your journal has a new password')
    }}
  >
    <h2>Change the password of your journal</h2>
    <Hidden />
    <Password name="current" label="Current password" />
    <NewPassword least={LEAST} />
  </Form>
)

const dayOf = (ms: number) => new Date(ms).toLocaleDateString('en-US', { month: 'long', day: 'numeric' })

/** For someone who found the code after all. */
const BringBack = ({ done }: { done: () => void }) => (
  <Form
    action="Open it"
    busy="Opening"
    wrong={
      account.value?.password === false
        ? 'That code is not right.'
        : 'That code is not right, or the password is not the one you sign in with.'
    }
    send={async (v) => {
      const own = account.value?.password === false
      const p = own ? newPassword(v) : v('current')
      if (tooWeak(p)) throw new Say(own ? tooWeak(p) : `${tooWeak(p)} Change it in Settings first.`)
      await bringBack(v('code'), p)
      done()
      say('Your encrypted journal is back')
    }}
  >
    <h2>Open your old journal</h2>
    <p>What you wrote since is added to it, and it is encrypted again.</p>
    <Hidden />
    <Code />
    {account.value?.password === false ? (
      <NewPassword least={LEAST} />
    ) : (
      <Password name="current" label="Your password" />
    )}
  </Form>
)

/** The last way out of a locked journal. */
const StartAgain = ({ done, back }: { done?: () => void; back: () => void }) => (
  <Form
    action="Start an empty journal"
    busy="Starting"
    send={async (v) => {
      await startAgain(account.value?.password === false ? '' : v('current'))
      done?.()
    }}
    after={
      <button type="button" class="wide" onClick={back}>
        Back
      </button>
    }
  >
    {!done && <Logo />}
    <h2>Start again?</h2>
    <p>
      Look for a device where your journal is still open first. There you can go to Settings, Encryption, Replace the
      key, and lose nothing.
    </p>
    <p>
      Otherwise nobody can open your journal. You can go on with an empty one, which isn't encrypted until you turn that
      on. What is stored in this browser goes into it. The old one is kept for 30 days, in case your recovery code turns
      up.
    </p>
    <Hidden />
    {account.value?.password !== false && <Password name="current" label="The password you sign in with" />}
  </Form>
)

const SHEETS = { key: NewKey, back: BringBack, on: TurnOn, off: TurnOff, code: NewCode, password: NewJournalPassword }
const TITLES = {
  key: 'Replace the key',
  back: 'Old journal',
  on: 'Encrypt',
  off: 'Turn off encryption',
  code: 'Recovery code',
  password: 'Journal password',
}

/** The part of the settings about it. */
export function EncryptionLines() {
  const [open, setOpen] = useState<keyof typeof SHEETS | null>(null)
  const me = account.value
  if (!me) return <p class="empty">Shown when the server is in reach.</p>
  const close = () => setOpen(null)
  const Content = open && SHEETS[open]
  return (
    <>
      <div class="line">
        <p>
          {me.sealed
            ? 'Only your devices can read your journal.'
            : able()
              ? 'Whoever runs the server can read your journal. Encrypt it, so that only your devices can.'
              : NOT_HERE}
        </p>
        {(me.sealed || able()) && (
          <button type="button" disabled={!me.username} onClick={() => setOpen(me.sealed ? 'off' : 'on')}>
            {me.sealed ? 'Turn off' : 'Encrypt'}
          </button>
        )}
      </div>
      {!me.username && <p class="quiet note">Set up your account first.</p>}
      {me.sealed && me.password === false && (
        <div class="line">
          <p>Your journal has a password of its own.</p>
          <button type="button" onClick={() => setOpen('password')}>
            Change
          </button>
        </div>
      )}
      {me.shelved && (
        <div class="line">
          <p>Your old encrypted journal is kept until {dayOf(me.shelved)}, in case your recovery code turns up.</p>
          <button type="button" onClick={() => setOpen('back')}>
            Open it
          </button>
        </div>
      )}
      {me.sealed && hasKey.value && (
        <div class="line">
          <p>If you lost a device or forgot an old password, replace the key.</p>
          <button type="button" onClick={() => setOpen('key')}>
            Replace key
          </button>
        </div>
      )}
      {me.sealed && (
        <div class="line">
          <p>If someone may have seen your recovery code, or you lost it, make a new one.</p>
          <button type="button" onClick={() => setOpen('code')}>
            New code
          </button>
        </div>
      )}
      {open && Content && (
        <Sheet title={TITLES[open]} onClose={close}>
          <Content done={close} />
        </Sheet>
      )}
    </>
  )
}

/** Opens the journal in a browser that has no key yet. */
export function Unlock({ done }: { done?: () => void }) {
  const [how, setHow] = useState<{ own: boolean; password: boolean } | null>(null)
  const [problem, setProblem] = useState('')
  const [byCode, setByCode] = useState(false)
  const [lost, setLost] = useState(false)
  const [origin, setOrigin] = useState<string>()
  useEffect(() => {
    http.call<Server>('GET', '/api/server').then(
      (s) => setOrigin(s.passkeys),
      () => {},
    )
    howToUnlock().then(setHow, (e) => setProblem(problemOf(e, '')))
  }, [])
  if (!able()) return <Alone problem={NOT_HERE} />
  if (!how)
    return done ? <p class={problem ? 'late' : 'quiet'}>{problem || 'One moment'}</p> : <Alone problem={problem} />
  if (lost) return <StartAgain done={done} back={() => setLost(false)} />
  // After a reset, the journal still has the password from before. An account without one gets a new one with the code.
  const reset = how.own && how.password
  const fresh = byCode && !how.password
  return (
    <Form
      action="Unlock"
      busy="Unlocking"
      wrong={byCode ? 'That code is not right, or the password is not the one you sign in with.' : undefined}
      send={async (v) => {
        const next = reset ? v('password') : fresh ? newPassword(v) : undefined
        if (next !== undefined && tooWeak(next))
          throw new Say(reset ? `${tooWeak(next)} Change it in Settings first.` : tooWeak(next))
        await unlock(byCode ? { code: v('code') } : { password: v('current') }, next)
        done?.()
      }}
      after={
        <>
          <button type="button" class="wide" onClick={() => setByCode(!byCode)}>
            {byCode ? 'Use the password instead' : 'Use your recovery code instead'}
          </button>
          <WithPasskey origin={origin} unlock done={done} />
          <button type="button" class="wide" onClick={() => setLost(true)}>
            I have neither
          </button>
        </>
      }
    >
      {!done && <Logo />}
      <h2>Unlock your journal</h2>
      <p>
        Your journal is encrypted.{' '}
        {reset
          ? 'You chose a new password since, but the journal still opens with the one from before, or with your recovery code.'
          : 'This browser asks only once.'}
      </p>
      <Hidden />
      {byCode ? <Code /> : <Password name="current" label={reset ? 'Password from before' : 'Password'} />}
      {reset && <Password label="The password you sign in with now" />}
      {fresh && <NewPassword least={LEAST} />}
    </Form>
  )
}

/** Asks before this browser sends anything that can be read. */
export const TurnedOff = ({ done }: { done: () => void }) => (
  <div class="signin">
    <h2>Encryption is off</h2>
    <p>
      The journal on the server is not encrypted any more. If you turned it off on another device, go on. If you did
      not, ask whoever runs the server first: whatever this browser sends from now on can be read there.
    </p>
    <div class="ends">
      <button type="button" onClick={done}>
        Not now
      </button>
      <button
        type="button"
        class="danger"
        onClick={async () => {
          await dropKey()
          done()
        }}
      >
        Go on without encryption
      </button>
    </div>
  </div>
)

/** A new password for someone who has only the recovery code. */
export function RecoverPage() {
  if (!able()) return <Alone problem={NOT_HERE} />
  return (
    <Form
      action="Save the password"
      busy="Saving"
      wrong="That username or code is not right."
      send={async (v) => {
        const p = newPassword(v)
        if (tooWeak(p)) throw new Say(tooWeak(p))
        await recover(v('username'), v('code'), p, v('device'))
        go('/', true)
      }}
      after={
        <p class="ways">
          <Link to="/">Back to sign in</Link>
        </p>
      }
    >
      <Logo />
      <h2>Use your recovery code</h2>
      <p>You have one if you encrypted your journal. This signs out all your devices.</p>
      <Username value={account.value?.username} />
      <Code />
      <NewPassword least={LEAST} />
      <DeviceName />
    </Form>
  )
}
