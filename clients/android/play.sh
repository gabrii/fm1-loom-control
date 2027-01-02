#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# Build the Android app as Google Play takes it, an app bundle, and sign it with your key:
#   clients/android/play.sh             build and sign: build/play/spool-8-VERSION.aab
#   clients/android/play.sh --build     only build: build/play/spool-8-VERSION-unsigned.aab
# It asks for the keystore's password (KEYSTORE=... for another than ~/Untitled.jks), and uploads nothing: what to do with the
# file is in play/README.md.
set -eo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
KEYSTORE="${KEYSTORE:-$HOME/Untitled.jks}"
VERSION=$(sed -n 's/.*versionName = "\(.*\)"/\1/p' app/build.gradle.kts)
CODE=$(sed -n 's/.*versionCode = \([0-9]*\).*/\1/p' app/build.gradle.kts)
OUT=build/play/spool-8-$VERSION

"${PYTHON:-python3}" ../../tools/release_key.py apps     # (the releases that this app will take)
./gradlew -q bundleRelease
mkdir -p build/play
cp app/build/outputs/bundle/release/app-release.aab "$OUT-unsigned.aab"
echo "built: clients/android/$OUT-unsigned.aab, version $VERSION ($CODE)"
[ "$1" = --build ] && exit 0

[ -f "$KEYSTORE" ] || { echo "no keystore $KEYSTORE: KEYSTORE=... says where it is"; exit 1; }
# (to the two programs in their environment, which no other user of the computer sees, and not as an argument)
read -rsp "Password of $KEYSTORE: " KEY_PASS && echo
export KEY_PASS
KEYS=$(keytool -J-Duser.language=en -list -keystore "$KEYSTORE" -storepass:env KEY_PASS) || { echo "$KEYS"; exit 1; }
NAMES=$(sed -n 's/^\(.*\), [A-Z][a-z]* [0-9]*, [0-9]*, PrivateKeyEntry.*/\1/p' <<< "$KEYS")
NAME="${KEY_NAME:-$NAMES}"
[ "$(wc -l <<< "$NAME")" -eq 1 ] && [ -n "$NAME" ] || { echo "KEY_NAME=... says which of its keys:"; echo "$NAMES"; exit 1; }
rm -f "$OUT.aab"
jarsigner -keystore "$KEYSTORE" -storepass:env KEY_PASS -signedjar "$OUT.aab" "$OUT-unsigned.aab" "$NAME" > build/play/sign.txt || { cat build/play/sign.txt; exit 1; }
jarsigner -verify "$OUT.aab" | grep -q "jar verified" || { echo "$OUT.aab isn't signed right"; exit 1; }
echo "signed: clients/android/$OUT.aab"
keytool -J-Duser.language=en -printcert -jarfile "$OUT.aab" | grep "SHA256:"
