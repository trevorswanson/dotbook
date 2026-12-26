# Releasing

**Once:** run `scripts/make-signing-key.sh` on your own computer. It makes the key that signs the Android app, puts it in
the repository's Actions secrets, and leaves you a copy. Keep that copy in a password manager. Phones only accept
updates signed with the same key, and GitHub can't show it to you again.

You don't need a Google developer account for any of this. From January 2027 Google starts blocking apps from unregistered
developers, country by country over several months, on phones with Google's services. Either turn on installs from
unverified developers on the phone (a one-time setup with a day's wait), or register the app with a free limited
distribution account, which covers 50 devices. See https://developer.android.com/developer-verification.

**Once, after the first build on `main`:** GitHub may make the new container package private, even in a public repository.
If so, open the package from the repository's page, then Package settings, Change visibility, Public. It can't be made
private again. Until then your server can't pull the image without signing in.

**Dev builds:** every push to `main` runs the tests (`.github/workflows/dev.yml`). If they pass, it replaces the image
`ghcr.io/<owner>/dotbook:dev` and the prerelease `dev`, which holds the signed APK. The version is `0.0.0-dev` and the
number of commits. The image doesn't need the signing key, the APK does. When pushes come quickly, the ones in between
are skipped.

**Each release:** Actions, Release, Run workflow, and enter a version higher than the last. It runs every test, then builds
the signed APK and the image for amd64 and arm64, and publishes both only if everything passed. Obtainium sees the new
release, and anything that follows `ghcr.io/<owner>/dotbook:latest` sees the new image.

The Android version code is the number of commits on `main`, for dev builds and releases alike, so a phone can go from
one to the other. Phones refuse a lower one, so release only from `main`, and never rewrite `main` to fewer commits.

## Rules that keep updates safe

- Never edit an entry in `migrations` in `server/store/store.go` that has been released. Add another.
- The server and the phones update at different times. Only add to the sync protocol: never rename a field, change what
  it means, or reuse a name. Older apps ignore fields they don't know, and the server passes them on.
