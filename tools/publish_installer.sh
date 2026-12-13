#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# Build and push the minimal LOOM-8 Control installer-only GitHub Pages site (standard + SD card).
#   tools/publish_installer.sh 0.35-rc1 [TARGET_BRANCH]
# Defaults TARGET_BRANCH to gh-pages. Run ./build.sh --release VERSION and
# ./build.sh --card --release VERSION first.
set -e
cd "$(dirname "$0")/.."
V="${1:?usage: tools/publish_installer.sh VERSION [TARGET_BRANCH]}"
BRANCH="${2:-gh-pages}"
PY="${PYTHON:-python3}"
PKG="app/build/loom-$V.fwsc"
CARD="app/build/loom-card-$V.fwsc"
[ -f "$PKG" ] || { echo "no $PKG: run ./build.sh --release $V first"; exit 1; }
[ -f "$CARD" ] || { echo "no $CARD: run ./build.sh --card --release $V first"; exit 1; }
"$PY" tools/make_installer_pages.py "$PKG" "$V" build/installer_pages "$CARD"
REMOTE="$(git remote get-url origin)"
SHA="$(git rev-parse --short HEAD)"
cd build/installer_pages
rm -rf .git
git init -q -b "$BRANCH"
git add -A
git commit -q -m "Installer site for LOOM-8 Control $V (from $SHA)"
git push -q -f "$REMOTE" "$BRANCH"
rm -rf .git
if [ "$BRANCH" = "gh-pages" ]; then
    REPO="$(printf %s "$REMOTE" | sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##')"
    gh api -X POST "repos/$REPO/pages/builds" >/dev/null 2>&1 || true
fi
echo "pushed installer site for $V to $BRANCH"
