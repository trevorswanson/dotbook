# Releasing

**Once:** run `scripts/make-signing-key.sh` on your own computer. It makes the key that signs the Android app, puts it in
the repository's Actions secrets, and leaves you a copy. Keep that copy in a password manager. Phones only accept
updates signed with the same key, and GitHub can't show it to you again.

**Once, after the first release:** GitHub makes a new container package private, even in a public repository. Open the
package from the repository's page, then Package settings, Change visibility, Public. It can't be made private again.
Until then your server can't pull the image without signing in.

**Each time:** Actions, Release, Run workflow, and enter a version higher than the last. It runs every test, then builds
the signed APK and the image for amd64 and arm64, and publishes both only if everything passed. Obtainium sees the new
release, and anything that follows `ghcr.io/<owner>/dotbook:latest` sees the new image.

The Android version code comes from the version: 1.2.3 is 1002003.

## Rules that keep updates safe

- Never edit an entry in `migrations` in `server/store/store.go` that has been released. Add another.
- The server and the phones update at different times. Only add to the sync protocol: never rename a field, change what
  it means, or reuse a name. Older apps ignore fields they don't know, and the server passes them on.
