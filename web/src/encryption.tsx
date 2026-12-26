// Turning encryption on and off, and opening an encrypted journal on a new device.
import { useEffect, useState } from 'preact/hooks'
import { Alone, DeviceName, Form, Logo, NewPassword, newPassword, Password, problemOf, Say, Username } from './account'
import { cleanCode, newRecoveryCode } from './core/lock'
import {
  account,
  changeJournalPassword,
  changeRecovery,
  checkPassword,
  decrypt,
  dropKey,
  encrypt,
  go,
  howToUnlock,
  recover,
  say,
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

function TurnOn({ done }: { done: () => void }) {
  const [password, setPassword] = useState('')
  const [code] = useState(newRecoveryCode)
  const own = account.value?.password === false
  if (password)
    return (
      <WriteDown
        code={code}
        action="Encrypt my journal"
        busy="Encrypting"
        done={async () => {
          await encrypt(password, code)
          done()
          say('Your journal is encrypted')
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
        if (!own) await checkPassword(p)
        if (weak) throw new Say(own ? weak : `${weak} Change it in Settings first.`)
        setPassword(p)
      }}
    >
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
      <Hidden />
      {own ? (
        <>
          <p>Choose a password for the journal. You keep signing in as you do now.</p>
          <NewPassword least={LEAST} />
        </>
      ) : (
        <Password name="current" label="Your password" />
      )}
    </Form>
  )
}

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

const SHEETS = { on: TurnOn, off: TurnOff, code: NewCode, password: NewJournalPassword }
const TITLES = { on: 'Encrypt', off: 'Turn off encryption', code: 'Recovery code', password: 'Journal password' }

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
  useEffect(() => {
    howToUnlock().then(setHow, (e) => setProblem(problemOf(e, '')))
  }, [])
  if (!able()) return <Alone problem={NOT_HERE} />
  if (!how)
    return done ? <p class={problem ? 'late' : 'quiet'}>{problem || 'One moment'}</p> : <Alone problem={problem} />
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
        <button type="button" class="wide" onClick={() => setByCode(!byCode)}>
          {byCode ? 'Use the password instead' : 'Use your recovery code instead'}
        </button>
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
