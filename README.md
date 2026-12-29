# Dotbook

A bullet journal on your own server, with a browser app and a native Android app that both work offline.

- **Write a line, press Task, Event or Note.** No symbols to type. Dates are read from what you write: "Dentist Jan 14
  3pm" goes to the future log and leaves a `<` on today's page.
- **Migrate, one task at a time.** Open tasks don't roll over by themselves. Each morning you carry them forward,
  schedule them, move them to a collection, or drop them. It tells you how often you've put a task off.
- **Future log, monthly log, habit tracker, collections**, and guided weekly and monthly reviews.
- **Offline first.** Every device keeps a full copy. When two devices change the same bullet offline, both changes are
  kept, and if both reworded it you choose which wording stays.
- **Without a server too.** The Android app can keep the journal only on the phone, with Android's own backup and an export
  to a file.
- **Yours.** One small container with a SQLite file. It can also keep a folder of Markdown files for Obsidian up to date.

How it works and why: [docs/DESIGN.md](docs/DESIGN.md). How it looks and why: [design/README.md](design/README.md).

## Run the server

Copy [compose.yaml](compose.yaml), set a password of at least 10 characters, and start it:

```sh
DOTBOOK_PASSWORD='something long' docker compose up -d
```

Then open port 8420, enter that password once, and choose the username and password you will sign in with. The data folder must belong to the user in `user:`. On Unraid:

```sh
mkdir -p /mnt/user/appdata/dotbook && chown 99:100 /mnt/user/appdata/dotbook
```

There are no numbered releases yet. The `dev` image is the newest `main` that passed its tests. To update:

```sh
docker compose pull && docker compose up -d
```

| Variable | |
|---|---|
| `DOTBOOK_PASSWORD` or `DOTBOOK_PASSWORD_FILE` | Required until the first account has a username and password of its own. Changing it doesn't sign out devices; do that in Settings. |
| `DOTBOOK_VAULT` | A folder to keep the journal in as Markdown. Give it a folder of its own inside your vault. It is one way: edits made in Obsidian are set aside, not read back. |
| `TZ` | Your time zone, such as `Europe/Amsterdam`, so that the Markdown copy knows which day it is. Defaults to UTC. |
| `DOTBOOK_URL` | The address where you open Dotbook, such as `https://journal.example.com`. Needed for mail and for single sign-on. |
| `DOTBOOK_SMTP_URL` or `DOTBOOK_SMTP_URL_FILE` | Your mail server, such as `smtp://user:password@mail.example.com:587`, or `smtps://` for port 465. Write `@` in the user name as `%40`. |
| `DOTBOOK_MAIL_FROM` | The sender, such as `Dotbook <dotbook@example.com>`. |
| `DOTBOOK_OIDC_ISSUER` | The issuer address of your OpenID Connect provider, such as `https://auth.example.com`. |
| `DOTBOOK_OIDC_CLIENT_ID`, `DOTBOOK_OIDC_CLIENT_SECRET` or `DOTBOOK_OIDC_CLIENT_SECRET_FILE` | What the provider gave you for Dotbook. |
| `DOTBOOK_OIDC_NAME` | What the button says after "Sign in with". Defaults to `single sign-on`. |
| `DOTBOOK_OIDC_GROUP` | A group at the provider, such as `dotbook_users`. Its members get an account by signing in, and nobody else can sign in that way. |
| `DOTBOOK_OIDC_GROUPS_CLAIM` | Where the provider lists someone's groups. Defaults to `groups`. |
| `DOTBOOK_DATA`, `DOTBOOK_ADDR` | Default to `/data` and `:8080`. |

**Use HTTPS.** Browsers only allow offline use over HTTPS, so put it behind your reverse proxy. The proxy should set
`X-Forwarded-For` and `X-Forwarded-Proto`, as Traefik and Caddy do by themselves. Without the first, someone who guesses
passwords also makes you wait to sign in.

**Don't put a login proxy in front of it** (Authelia, Authentik forward auth and the like). The apps sync in the
background and can't follow a login page. Dotbook has its own sign-in, with a token for each device that you can revoke,
and can use such a service itself, as described under single sign-on.

**Updates** are safe to automate. Before changing the database, the server saves a copy to `backups/`, and if the change
fails it stops with the old data untouched. It also saves a copy every day and keeps 14.

**Other people** can have an account with a journal of their own. The first account is the admin's. Under Settings, People,
the admin makes invite links, resets passwords, and turns off or deletes accounts. The admin can't open other journals in
the app, but whoever runs the server can read its files.

**Mail** is optional. With it, people can reset a forgotten password themselves, after adding their address under Settings,
Account, and the admin can let anyone register. Set the three mail variables, then add your own address to try it.

**Single sign-on** is optional and works with any OpenID Connect provider, such as Authentik, Authelia, Keycloak or Pocket
ID. Add Dotbook there as a confidential web client, with `https://journal.example.com/api/provider/callback` as the
redirect address and the scopes `openid` and `profile`, and set the variables above. Then link your account in the browser
under Settings, Account.

To let new people in, name a group in `DOTBOOK_OIDC_GROUP`. Whoever is in it picks a username the first time they sign in,
and has an account from then on. The provider has to tell Dotbook the groups. If it has a scope named `groups`, allow that
for Dotbook too; Keycloak needs a group membership mapper on the client. If members are turned away, the log of the server
says whether any groups came. Without a group, one choice under Settings, People, lets in either
everyone who can sign in at the provider or nobody new.

Accounts made this way have no password; the admin's reset link gives them one, in case the provider is gone. Taking someone
out of the group or turning them off at the provider keeps them from signing in there again, but doesn't sign out their
devices here, so turn off their account in Dotbook too.

**Passkeys** sign you in with a fingerprint, face or PIN instead of a password. They need `DOTBOOK_URL` and HTTPS. Add one in
the browser under Settings, Passkeys. The Android app opens the browser to use it, and comes back signed in, so the server
doesn't have to be reachable from the internet. A passkey belongs to the address in `DOTBOOK_URL`: if you change that, sign in
with your password and add new ones.

**If you forget your password** and have no mail, make a link to choose a new one, and open it within an hour:

```sh
docker exec dotbook /dotbook reset yourname
```

This signs out your devices, which keep what they haven't sent until you sign in on them again.

**Deleting an account:** everyone but the admin can do it in the app or the browser, under Settings, Account. It is off at
once, and signing in within 14 days brings it back. After that the account, its journal and the journal's copies are erased. The username
and email address stay in the copies of `accounts.db` for two more weeks. The Android app can keep the journal on the phone.

**Deleted entries** are erased from the server and your devices after 30 days. The daily copies keep them for two weeks
more. Copies named `before-v…` are never removed, so delete those yourself once you no longer need them.

**To restore a backup,** stop the container, delete `dotbook.db`, `dotbook.db-wal` and `dotbook.db-shm`, copy a file
from `backups/` to `dotbook.db`, and start it. Devices then send back anything the backup lacked, and those you signed out
stay out. Sign-ins are in `accounts.db`, with copies in `backups/accounts/`. Restoring one of those signs out every device.
Journals of other accounts have a folder each in `journals/`, with their own `backups/`.

**To go back to a version from before accounts,** restore the copy named `before-v2-…` in the same way, and then start the
older version. It refuses the newer file.

**If you lose a phone,** sign it out under Devices in Settings on another device. It can't sync from then on, but it keeps
the copy of the journal that it already has, so rely on the phone's own lock, or erase it with Google's Find Hub.

## Encrypt your journal

Without this, whoever runs the server can read every journal on it. Turn it on under Settings, Encryption, in the browser
or the app. Your devices then encrypt everything before they send it. Each account chooses for itself.

- **Nobody can get it back for you.** You write down a recovery code, which opens the journal if you forget your password.
  If you lose the password, the code and every device that is unlocked, the journal is gone for good. You can then start an
  empty one. The old one is kept for 30 days, in case the code turns up.
- **If you lose a device,** sign it out, and then choose Replace key under Settings, Encryption, on another one. The lost
  device keeps what it has, but can't read anything new.
- Your password needs at least 14 characters, because someone with a copy of the server's files can guess for as long as
  they like. If you only use single sign-on, you choose a password for the journal alone.
- Update the app on all your devices first. Each asks for the password once, and then stays unlocked.
- In the browser it needs HTTPS.
- The server deletes its readable copies, including its own backups. It can't delete copies that you made elsewhere, such
  as a backup of the data folder. The Markdown files for Obsidian are removed and not written any more.
- A passkey can open the journal too, if whatever keeps it supports that. If it doesn't, it only signs in, and Dotbook asks
  for the password once on each device.
- After a password reset, the journal still opens only with the password from before, the recovery code or a passkey. Dotbook then
  asks for it, and moves the journal to the new password. If you have neither, choose Replace key on a device where the
  journal is still open.
- The server still sees how much you write, when, and from which device. In the browser it also delivers the app itself, so
  a server that was taken over could send one that gives your password away. The Android app doesn't have that weakness.

No outside expert has reviewed the encryption yet.

## Install the Android app

On a phone with [Obtainium](https://github.com/ImranR98/Obtainium), open
[this link](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.trevorswanson.dotbook%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ftrevorswanson%2Fdotbook%22%2C%22author%22%3A%22trevorswanson%22%2C%22name%22%3A%22Dotbook%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Atrue%2C%5C%22versionSource%5C%22%3A%5C%22releaseTitle%5C%22%2C%5C%22releaseTitleAsVersion%5C%22%3Atrue%2C%5C%22filterReleaseTitlesByRegEx%5C%22%3A%5C%22-dev%5C%22%7D%22%2C%22overrideSource%22%3Anull%7D)
to follow the dev builds. Or add this repository's address there yourself, with "Include prereleases" on and "Version
source" set to "Version from release title". You can also download the APK from
[the dev release](https://github.com/trevorswanson/dotbook/releases/tag/dev). Android 8 or later.

Enter your server's address, or choose "Use only this phone" for a journal without a server. You can turn on
sync later under Settings. Android's backup includes the journal in both cases, if backup is on and the phone has a screen lock.
Settings, Backup also exports it to a file, which is not encrypted, and imports one.

From Android 17, allow "nearby devices" when it asks: that is how an app may reach a server on your home network. To log
without opening the app, long-press its icon, or add the "Log a bullet" quick settings tile or widget. You can also share
text to it from other apps. The Review page offers a notification when a week or month is ready to review; change when it
comes in Settings.

The "Today" widget puts today's page on the home screen: press a bullet to tick a task off, or the words to open the entry.
The "Habits" widget has a box for each day of this week: press one to tick it, or a habit's name to tick today. When it is
narrow, it shows only the last few days. Long-press either widget, or open the app's Settings, to change how it looks. The
app keeps its own look.

## Keys in the browser

`n` write, `Enter` log, `Ctrl+1` `Ctrl+2` `Ctrl+3` log as task, event, note. `t` `m` `f` `c` `r` switch pages, `/` search. When
migrating, each button shows its key, and `z` takes back the last decision.

## Work on it

```sh
cd server && go build -o ../build/dotbook . && go test ./...   # the other tests use this binary
cd web && npm ci && npm test && npm run build                   # writes into server/web/dist
cd android && ./gradlew :core:test :app:testDebugUnitTest       # needs the Android SDK
```

Checks that CI runs besides the tests, and what puts the layout right:

```sh
cd server && gofmt -w . && go vet ./...
cd web && npm run format && npm run check                       # also covers e2e and design
cd android && ./gradlew ktfmtFormat
```

`spec/*.json` holds the cases that the browser and Android versions must both pass. A bug in where entries show starts with
a new case in `spec/journal.json`. After changing `design/tokens.json`,
run `node design/build.mjs`. Releases: [docs/RELEASING.md](docs/RELEASING.md).
