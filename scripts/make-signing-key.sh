#!/bin/sh
# Makes the key that signs the Android app and stores it in this repository's Actions secrets. Run it once.
# Needs the GitHub CLI, signed in, and either keytool (part of any JDK) or Docker.
set -eu
umask 077
repo=${1:-trevorswanson/dotbook}
file=dotbook.keystore
[ ! -e "$file" ] || { echo "$file is already here. Phones only take updates signed with the same key, so keep using that one."; exit 1; }
secrets=$(gh secret list --repo "$repo") # stops here if gh isn't signed in, before making anything
if echo "$secrets" | grep -q '^ANDROID_KEYSTORE[[:space:]]'; then
  echo "$repo already has a signing key. Replacing it would stop updates on every phone."; exit 1
fi
password=$(LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 32)
export password
set -- -genkeypair -keystore "$file" -storetype PKCS12 -alias dotbook -keyalg RSA -keysize 4096 -validity 20000 -dname CN=Dotbook -storepass:env password
if command -v keytool >/dev/null; then keytool "$@"
else docker run --rm -u "$(id -u):$(id -g)" -e password -v "$PWD:/w" -w /w eclipse-temurin:21-jdk keytool "$@"; fi
printf %s "$password" > "$file.password"
chmod 600 "$file" "$file.password"
base64 < "$file" | tr -d '\n' | gh secret set ANDROID_KEYSTORE --repo "$repo"
printf %s "$password" | gh secret set ANDROID_KEYSTORE_PASSWORD --repo "$repo"
echo "Done. Move $file and $file.password to your password manager now, then delete them here."
echo "GitHub can't show them again, and without them the app can never be updated in place."
