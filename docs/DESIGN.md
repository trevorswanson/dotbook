# Dotbook design

A digital bullet journal. Each person has a journal of their own. One small container holds the data. A browser app and a native
Android app both work offline and sync through it.

## What it has to be good at

1. **Capture without markup.** Type, then press one of three pens: Task, Event, Note. Nobody types a symbol.
2. **Migration as a daily decision.** Open tasks do not roll over by themselves. Each one is carried forward,
   scheduled, moved to a collection, finished or dropped, one at a time.
3. **Dates decide where a bullet belongs.** A bullet with a later date leaves today for the page it belongs to,
   and today's page keeps a mark that says where it went.

## Data model

Everything is a **record**: an id, a type, and a set of fields. Each field carries its own timestamp.

| Type | Id | Fields |
|---|---|---|
| `item` | random | `kind` task/event/note, `text`, `body`, `log`, `order`, `date`, `time`, `by`, `parent`, `done`, `dropped`, `star`, `idea`, `created` |
| `mark` | item + page | `item`, `log`, `order`, `to`, `at` |
| `collection` | random | `title`, `order`, `archived` |
| `habit` | random | `name`, `goal` (days a week), `order`, `archived`, `created` |
| `tick` | habit + date | `habit`, `date`, `on` |
| `review` | period, such as `w:2026-12-21` (first day of the week) or `m:2026-12` | `a1` to `a4`, `done` |
| `settings` | `settings` | `weekStart` (0 is Sunday), `hours24` |
| `conflict` | hash | `item`, `field`, `value`, `at`, `resolved` (made by the server only) |

Any record can have `deleted`. Its words stay for 30 days, for undo and for devices that were away. Then the server
empties them everywhere, as an edit of its own. Conflicts that were settled lose their wording in the same way.

`log` is the page a bullet lives on:

| Value | Page |
|---|---|
| `d/2026-12-25` | daily log |
| `m/2026-12` | monthly log, task page |
| `f/2027-03`, `f/someday` | future log |
| `c/<id>` | collection |

### One bullet, many pages

On paper, migrating means writing the task again, and the old page keeps a `>`. Copying records would do the
same here, but copies are bad for sync: two offline devices that migrate the same task would make two tasks, and
finishing one copy while the other device moves it would lose the completion.

So a bullet is **one** record. Migrating changes its `log` and leaves a `mark` on the old page. Old pages still
read as they do on paper (`>` moved forward, `<` put in the future log), while done, text and page are separate
fields that merge separately. The number of marks is how often a task has been put off, which the migration
screen shows.

The cost: rewording a task rewords it on its old pages too.

### Where an entry shows

An entry lives on one page. Its date decides which, and it makes no difference whether the date was typed, picked or
added later:

| Entry | Lives on |
|---|---|
| No date | The page it was written on: a day, the month's list, a month of the future log, a collection |
| Dated this month | That day's page |
| Dated in a later month | That month in the future log |
| Due by a date (tasks only) | Where it was written. The date is when it's due, not where it goes |
| Dated, in a collection | The collection |

Every page then shows what belongs there by date, wherever it lives, and shows it once:

- **A day** shows what was written there, and under "Dated" anything dated that day from another page. Today adds what
  is overdue.
- **A month** shows each dated entry on its day and everything else in the list. Nothing is in both.
- **The future log** shows each entry in the month of its date, or in the month it was put in.

Taking the date away puts an entry back in the month's list. Moving an entry to a day dates it if it had a date or if the
day is still to come. A page that has been written on keeps a mark for what left it. A day still to come doesn't, because
that was only a change of plan.

The place is shown before saving, and one tap keeps a dated line on the page where it was written.

### Where the logging box writes

The box is on every page except the settings, and what is typed stays in it on the way to another page. Without a date, an
entry goes to:

| On screen | Goes to |
|---|---|
| A day, a month or a collection | That page |
| The future log | Next month |
| Setting up a month | That month's list |
| A monthly review | The list of the month after it, or this month if that one is over |
| A weekly review | The first day of the week after it, or tomorrow if that week has begun |
| Anything else | Today |

When that isn't the page on screen, the box says so while typing, and a notice with Undo says it again after.

`spec/journal.json` has these rules as cases that both apps and the Obsidian export must pass. The apps also make thousands of random edits, on one
device and on two that sync, and check after each that every entry shows once where it belongs and that undo restores
everything.

### Turning pages

A day turns with the arrows or a swipe to the side. In the Android app, Back leads to where the days were opened
from, not through each day that was turned. A swipe that starts at the edge of the screen is always the device's own Back.

This month opens with today a third of the way down, and its title stays in view. Coming back to it finds it as it was left.

### Zooming out

Pressing a day's title, or the calendar between the arrows, shows its month as a grid, and pressing the month shows the year. A day is
shaded when its page has something on it: written there, dated that day, or a mark for what left. A month is shaded when
anything is on one of its days, in its list or in its part of the future log.

The Review tab asks for what is due (open tasks from earlier days, and last week and last month if something was logged in
them and they aren't reviewed) and otherwise starts with the reviews: a year at a time, one row for each month with the weeks that start in it, back to the first page.
A review asks about the open tasks from days before today. On the last day of its week or month it asks about today's too, since the
evening reminder comes while that day is still going, and a weekly review then carries tasks to tomorrow.
Reviews are kept by the first day of their week, so those from before a change of "Week starts on" stay in their row.

### Settings

What is about the journal is a record and the same everywhere: the first day of the week (any of the seven), and how times read. What is about
a screen stays on that device and never syncs: theme, text size, spacing, paper and reminders. Signing out keeps those.

The settings say in one line how this device stands: "Up to date" after an exchange with the server that left nothing to
send, or how many changes are waiting. The last sync stands under it: "3 minutes ago" for the first five minutes,
the time for a day, and then the date and time as the device's language writes them. What keeps it from syncing comes last.

## Sync

**Per-field last write wins, ordered by a hybrid logical clock, through one server.**

- Every edit stamps the fields it changes with `<ms>-<counter>-<device>`, a string that sorts in time order.
- A device keeps a full local copy and a list of pending field changes. Everything works from the local copy.
- `POST /api/sync` sends pending changes and a cursor, and returns every record changed since the cursor. The
  server merges field by field, in one transaction, and gives each changed record a new sequence number.
- Merging is idempotent and order-independent, so a request that is retried or half received does no harm.
- `GET /api/wait` holds a request open until something changes, so an open app updates within a second or so.

**When two devices change the same thing offline**

| Both changed | Result |
|---|---|
| Different fields (one finished it, one moved it) | Both changes are kept |
| The same page, flag or date | The later change wins |
| The same words | The later wording shows. The other is saved as a `conflict` record, and the bullet offers it back |

The server can tell a real conflict from a normal edit because each pending change names the version it was based
on (`base`).

**Clocks.** Devices correct their stamps by the server's clock. The server refuses stamps more than five minutes
ahead, and the device restamps and retries. Otherwise one phone set to next year would win every edit until then.

**Restoring a backup.** Every database has an epoch id, and every backup is written with a new one. A device that
sees an unknown epoch starts again from zero and sends everything it has, so entries made after the backup come
back from the devices.

**Why not something else**

- *A CRDT library (Automerge, Yjs):* needed for people typing in the same paragraph at once. Bullets are one-line
  records with one owner. It would add an opaque storage format and a second implementation to trust on Android.
- *CouchDB and PouchDB:* conflicts are per document, so "finished here, moved there" would conflict every time.
- *Files and a file syncer:* see Obsidian below.

**Versions.** The server and the phone update separately. The server never needs to know every field: unknown
types and fields are stored and passed on. Changes to the protocol add things and never rename or reuse them. Each
request carries a protocol number, and the server keeps accepting older ones.

## A journal on one phone, without a server

The Android app can be used without a server. It is the same journal with the sync left out, so every page, widget and
reminder works as usual. Such a phone keeps no list of changes to send, which would otherwise hold a second copy of
everything. It erases the words of deleted entries after 30 days by itself, and makes up the name that its stamps end in.

**Turning on sync** signs in and then sends everything, as after a restored backup. This journal never belonged to an account,
so the rule about whose journal a device has doesn't apply. Instead the app asks before anything is sent, if the
account has a journal already: the two become one and can't be taken apart. Where both have an answer in the same review,
the server keeps the earlier one as a conflict. Habits have ids of their own, so one that is in both shows twice.

## Copies outside the server

**Android's backup** takes the journal and the choices made in the app, with or without a server. On Android 9 and later the
phone's screen lock encrypts it, so Google can't read it; without a screen lock, or on Android 8, nothing goes to the cloud.
A direct move to a new phone always takes it. Android skips an app with more than 25 MB, without a word, so the settings say
when a journal has outgrown it.

The sign-in, the key of an encrypted journal and the phone's name in the stamps are in a file of their own (`phone.xml`) that
is never copied. Two phones with one name could not tell their edits apart, and a restored sign-in could not be ended
separately. So a restored phone shows its journal and asks for the sign-in before it syncs. It also remembers that there
was a key, and sends nothing until it has the key again.

**A file.** The app exports the journal in the format of the server's `/api/export`, and imports both. An import is a merge
by the same stamps as a sync, so importing twice changes nothing, and what was edited since stays. It takes only what the
server would take, because one record that the server refuses would block every later sync. Stamps from the future become
now, or the entries could not be edited until then.

## Reminders for reviews

A review is due when its week or month is over, something was logged in it, and it isn't done. Both apps then show it on
today's page, after open tasks and what waits for the month.

The Android app can also send a notification: at 7 PM on the last day, or at 9 AM the day after. The phone plans it
itself, so it needs no push service and works without the server. It syncs first if it can, so that a review done in the
browser isn't asked for again. Each review is asked for once, and not after the third day. WorkManager runs the check once
a day, so it can come some time after the hour when the phone is asleep. That costs less than an exact alarm, which needs
one more permission.

The browser app has no notifications. A browser can't plan one for later while the page is closed (the Notification
Triggers API was dropped), so the server would have to send it through Google's, Mozilla's or Apple's push service.

## Today on the home screen

The Android app has a widget with today's page: the same entries in the same order, without what has moved on or was dropped.
Pressing a task's bullet ticks it off or takes that back, and pressing the words opens the entry. An overdue task that is
finished there stays until midnight, because the widget has no Undo. In the app it leaves the page at once.

The widget is drawn again whenever the journal on the phone changes, at midnight, and when the clock is set. It reads the
phone's own copy, so it works without the server, and news from other devices comes with the background sync.

Each widget has its own theme, text size, spacing and paper, whatever the app's are, and stands on the same grid. The
list scrolls over the dots, because a home screen can't move them along. A long press on the widget
opens these settings since Android 12. The app's own settings lead there too, because older launchers show them only
when the widget is placed, and some don't open them at all.

It shows the entries of an encrypted journal too. Encryption keeps the journal from the server, not from its owner.

## Habits on the home screen

The habits have a widget of their own, drawn at the same moments and with the same settings. It shows this week, because a
habit's goal is in days a week, with the count under the name unless it is compact. A box is one step of the grid, which is
small to press, so the name ticks today too. A widget too narrow for seven boxes and a name shows the last few days up
to today instead, as many as fit. The title opens the habits on the month's page, where they are added and changed.

The boxes and the dots are both measured from the end of the line, so they fit each other even where a launcher is wrong
about the widget's size.

## Obsidian

**Decision: the server writes a Markdown vault. It doesn't read one back.**

Two-way sync would make the files the source of truth. The daily note would then be one file that both devices
write to all day, which is exactly where file syncing conflicts, and Obsidian Sync, Syncthing and Git all settle
that per file or per line. Bullets also have no identity in Markdown, so an edited and moved line looks like one
deletion and one new line. Keeping ids in the text would mean symbols in every line, which is what this app is
meant to avoid.

A one-way vault keeps most of the value: the journal is in plain files, can be searched and linked in Obsidian
next to other notes, and can be read without this app. Set `DOTBOOK_VAULT` to a folder and the server keeps it
current:

    Daily/2026-12-25.md   Monthly/2026-12.md   Future log.md
    Collections/<title>.md   Reviews/Week of 2026-12-21.md

Tasks use `- [ ]`, `- [x]`, `- [>]`, `- [<]` and `- [-]`, and events use `- [o]`, which bullet journal themes
for Obsidian draw as symbols. Entries show where the apps show them (see above): a daily file has what is dated that day
under "Dated", and a monthly file has the list and then the calendar. What is overdue, and which months are ahead, depends
on the day, so the server also writes just after midnight in its time zone (`TZ`). The server only rewrites files whose content changed and only touches files it made.

## Pieces

| Piece | Choice | Why |
|---|---|---|
| Server | Go, one static binary, SQLite | A small image with no shell and no second container for a database. Writes are a few pages per sync. |
| Browser | TypeScript, Preact, IndexedDB, service worker | Installable, and works offline. |
| Android | Kotlin, Jetpack Compose, SQLite | Native. The sync engine and page logic are plain Kotlin, tested on the JVM against the real server. |
| Shared rules | `spec/*.json` | The date reader, page rules, clock and merge exist in two or three languages. All of them run the same test cases. |

## Accounts and sign-in

Each account has one journal, and each journal is a SQLite file of its own. `accounts.db` holds the accounts and their
devices. The first account owns `dotbook.db`, the journal from before there were accounts; the others are in
`journals/<id>/dotbook.db`. The alternative was an owner on every record in one file. Separate files mean that sync and
backups work on one journal as before, that one can be restored or deleted by itself, and that a mistake in a query can't
show one person another's entries. A journal is opened when it is needed and closed after ten idle minutes.

**The server never sees a password.** The device runs it through Argon2id with a salt from `POST /api/kdf` and sends a
secret made from the result. The other half of the result is kept on the device, to open an encrypted journal with. The
server keeps a SHA-256 of the secret, which is enough because the slow part is done: a guess still costs an Argon2id run.
A name without an account gets a made-up salt, always the same one, so that asking doesn't tell who has an account.

**The first account** starts without a username. Until it is claimed, `DOTBOOK_PASSWORD` signs in to it, as it always did,
so devices and apps from before accounts keep working. `POST /api/claim` takes that password once, with a username and a
new password. After that `DOTBOOK_PASSWORD` does nothing.

**Limits.** An account can have 40 requests to its journal open at once, and a journal of 100 MB, which the admin can
change. The admin's own journal has no size limit. A full journal can still be read; what a device writes stays on it.

**Joining takes a link.** An invite from the admin and the mail after open registration are the same thing: a code that
makes one account. Codes are 128 random bits, kept as a SHA-256, and stand behind the `#` in the link, which browsers don't
send, so they don't end up in a proxy's log. Asking for a reset or an account gives the same answer whether or not the
account exists, and the mail goes out in the background so that the time it takes doesn't tell either. Links use
`DOTBOOK_URL`, because the address in a request can be made up. A mailed link works for an hour, the admin's reset link for a
day and an invite for a week.

**Single sign-on** uses OpenID Connect's code flow, with PKCE, a state and a nonce. The server trades the code itself, and
the app gets a ticket that works once, for ten minutes. The ticket only works together with something that the app which
started has kept: a cookie in the browser, or on Android a random proof whose hash went along at the start. So a link to
the end of someone else's sign-in does nothing, and neither does a ticket that another Android app catches. An account is
found by the provider's issuer and subject, never by email address or name, which can move to someone else. That is why an
existing account has to be linked first, with its password. The provider is asked for its settings when they are first
needed, so the server starts without it. With `DOTBOOK_OIDC_GROUP`, every sign-in and every new link needs that group, from
the signed token or, when that doesn't list groups, from the provider's userinfo address. Being in it is all that a new
person needs, because whoever manages the group has already decided.

**Passkeys** (WebAuthn) are used in the browser only, also by the Android app: it opens a page, and gets a ticket back as it
does from single sign-on. Android's own way needs Google to read a file from the server, and many of these servers are only
reachable at home. The server checks the signature, the challenge, the address, and that the person unlocked the passkey. It
doesn't ask who made the device. Adding one takes the password, because a passkey lets someone in for good. Removing it, and
turning off an account, works at once.

**Deleting an account** signs out every device at once, and erases the account and its journal 14 days later. Until then the
right sign-in gets no session but a one-time ticket, which either takes the deletion back or erases everything at once. A
deletion can therefore be undone, also one by someone who got hold of an unlocked device, and nobody has to remember to
finish it. The daily copies of `accounts.db` keep the username and email for two more weeks, so the last trace is gone
within a month. The admin can't delete their own account: nobody could manage the server any more. On Android the journal can
stay on the phone, as one without a server. It is synced a last time first, because the server's copy goes too.

**A device with a journal only signs in to that journal's account.** A device that meets an unknown journal sends it
everything it has, which is how a server that lost its data gets it back. Without this rule, signing in as someone else
would put one person's journal into another's. An account with the same username passes, because that is what a server
that was set up from nothing again looks like. The cases are in `spec/accounts.json`.

Every device has a token of its own, which ends when it is signed out, after 90 days without use, and when the password is
changed on another device. The apps can't follow a proxy's login redirect in the background, so a forward-auth proxy must
not sit in front of `/api`.

## Encryption

A journal can be encrypted on the devices, so that the server holds nothing it can read. Each account chooses for itself.

It sits between the sync engine and the network. The local copy, undo and the page rules don't know about it, and the
server merges encrypted values as it merges any other, by their stamps.

- **Each value is encrypted by itself** with AES-256-GCM and a random nonce. Inside is `[id, type, field, value]`, so it
  can be read without anything else. Spaces fill it up to a multiple of 128 bytes, which hides whether a value is a tick
  or a date.
- **It is tied to its place.** The record, the field and the stamp are authenticated with it, so the server can't move a
  value, give it another time or change it unnoticed. A device that meets such a value in a record that it can otherwise
  read stops syncing and says so. A record of which it can read nothing is left out, see below.
- **Ids and field names are codes,** made with HMAC-SHA256, because an id like `tick:<habit>:2026-12-25` says enough. The
  same field of two records has two codes, and every record has the same type.
- **Conflicts.** The server can't tell words from other values, so it keeps every value that lost to an edit made without
  knowing about it. The devices decrypt it, and offer it back when it is words that differ from what is there.
- **No mixing.** An encrypted journal takes only encrypted values and refuses apps that don't encrypt, which keep their
  changes until they are updated. An app that encrypts refuses a journal that isn't encrypted.

The key for values and the key for codes are both made from one random journal key. `spec/seal.json` was written by a third
implementation, and both apps have to agree with it. The server still sees when something is edited, on which device, and
roughly how much.

**The journal key is random, and the server keeps it locked** in two copies: one opens with the password, one with the
recovery code. The password's Argon2id result gives two values that don't tell anything about each other: the secret to
sign in with, and the key of the lock. The code is 140 random bits, so it needs no slow hash, and gives its two values the
same way. The server hands out a copy only for the right secret, so a stolen device token isn't enough to start guessing.
`spec/lock.json` has the cases, also written by a third implementation.

**A passkey can hold a third copy.** With WebAuthn's PRF extension it makes a secret that only it can make, and that takes the
place of the recovery code in the scheme above. The Android app gets the journal's key from the browser in the link that
brings it back. It is encrypted for a key pair that the app made for this one time (`spec/handoff.json`), and the link names
the app, so that no other app gets it. A new journal key makes these copies useless, so they are deleted, and each passkey
has to be allowed again.

**A device proves that it has the key** once, before it may sync an encrypted journal. Without that, a signed-in device
without the key could fill the journal with values that no other device can read.

**Every sync says which key it uses,** with the same proof, and the server refuses any but the one the journal has
now. To have shown a key once isn't enough: when it is replaced, another tab of the same browser or a sync that was
under way still has the old one. Apps from the first days of encryption don't say it, and could leave records behind
that nothing can read. A device whose key the server has checked leaves those out. The next new key drops them.

**Turning it on or off writes a new journal.** The device sends all of it, in the new form, to a new file next to the old
one. Then the server switches the account over, but only if nothing was written to the old journal since; otherwise the
device sends the rest and tries again. The other devices notice the new epoch and start over with it, without losing
what they hadn't sent. The server then deletes the old file with its backups. A move that isn't finished changes nothing.

**A device never goes back to plain text by itself.** The server could claim that encryption was turned off, so a device
that has a key stops and asks the person first.

**After a password reset** the server can't open the old lock, and must not be able to. The journal keeps the password from
before, until a device opens it with that or with the code and locks it with the new one.

**Replacing the key** is the same move, from one encrypted journal to another. It keeps out a device that was lost, and it
is the way back for someone who forgot the password from before a reset but still has the journal open somewhere. That
needs the account's password too, so whoever finds an unlocked device can't lock the owner out. Accounts without a password
need the journal's.

**When nothing opens a journal,** its owner can go on with an empty one. The server keeps the encrypted one with its keys for
30 days, and the recovery code brings it back. The device then adds what was written in between, in the same way as after a
restored backup. There is room for one such journal and it can't be pushed out, because otherwise someone who got into an
account could delete a journal by doing this twice.

**Erasing deleted words** after 30 days is up to the devices, because the server can't tell which values are words.

**On the devices** the key is kept in the browser's database in a form that scripts can use but not read out. Android wraps it
with a key from the Android Keystore. The local copy itself isn't encrypted; that is left to the device's own lock.

## Database upgrades

Migrations run at start, each in a transaction, after a copy of the database is saved to `backups/`. If one fails,
the server exits and the old data is untouched. A server that finds a database from a newer version refuses to
start instead of guessing.
