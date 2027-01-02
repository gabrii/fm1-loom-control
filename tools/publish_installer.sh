#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# Build SPOOL-8's site (tools/make_installer_pages.py) and put it at https://gabrii.com/spool/: the folder spool/ of
# gabrii/gabrii.github.io, the repository that GitHub Pages serves as gabrii.com. Its address until then, loom/, gets a page for each of the
# site's that goes on to the new one (tools/forward_site.py). The rest of that repository stays as it is.
#   tools/publish_installer.sh 0.45
#   tools/publish_installer.sh 0.45 0.45-2      the firmware 0.45 with the apps of the release spool-0.45-2
# Run ./build.sh --release VERSION, ./build.sh --card --release VERSION and clients/web/build.sh first, and publish the release spool-VERSION with
# its APK: the page links to it.
# The release goes into the list that the apps read, releases/ (tools/release_list.py), and that list is signed once there is a key
# (tools/release_key.py). A new one needs NOTES=FILE, what is new in it for who updates from the app, a sentence a line. What releases/ has from before is kept as it is, out of
# the repository that the site is in: nothing else has those files.
# SITE_REPO and SITE_DIR put it elsewhere: another repository that is there already (a folder's path for one on this computer), and the folder
# in it. OLD_DIR is the folder that goes on to it, none when it's empty. The apps know releases/ at gabrii.com/spool/ only: it can't move.
set -e
cd "$(dirname "$0")/.."
V="${1:?usage: tools/publish_installer.sh VERSION [RELEASE]}"
R="${2:-$V}"
SITE_REPO="${SITE_REPO:-gabrii/gabrii.github.io}"
SITE_DIR="${SITE_DIR:-spool}"
OLD_DIR="${OLD_DIR-loom}"
case "$SITE_DIR" in ""|.*|/*|*..*) echo "SITE_DIR is a folder in $SITE_REPO, not '$SITE_DIR'"; exit 1;; esac
case "$OLD_DIR" in .*|*/*|"$SITE_DIR") echo "OLD_DIR is another folder in $SITE_REPO, not '$OLD_DIR'"; exit 1;; esac
PY="${PYTHON:-python3}"
[ -z "$NOTES" ] || [ -f "$NOTES" ] || { echo "no $NOTES"; exit 1; }
PKG="app/build/loom-$V.fwsc"
CARD="app/build/loom-card-$V.fwsc"
[ -f "$PKG" ] || { echo "no $PKG: run ./build.sh --release $V first"; exit 1; }
[ -f "$CARD" ] || { echo "no $CARD: run ./build.sh --card --release $V first"; exit 1; }
APP=clients/web/build/app
[ -f "$APP/index.html" ] || { echo "no $APP: run clients/web/build.sh first"; exit 1; }
REPO="$(git remote get-url origin | sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##')"
# (until 0.47-3 a release was lc-VERSION, and its APK loom-control-VERSION.apk)
for T in "spool-$R" "lc-$R"; do
    REL="$(gh release view "$T" -R "$REPO" --json assets,publishedAt --jq '.publishedAt[:10], .assets[].name' 2>/dev/null || true)"
    [ -z "$REL" ] || break
done
printf '%s\n' "$REL" | grep -qxF -e "spool-8-$R.apk" -e "loom-control-$R.apk" ||
    { echo "no spool-8-$R.apk in a release spool-$R of $REPO: publish that first, the page links to it"; exit 1; }
"$PY" tools/make_installer_pages.py "$PKG" "$V" build/installer_pages "$CARD" "$(printf '%s\n' "$REL" | head -1)" "$R"
SHA="$(git rev-parse --short HEAD)"

rm -rf build/site_repo build/site_releases build/site_releases_before
case "$SITE_REPO" in
    /*) git clone -q "$SITE_REPO" build/site_repo;;
    *) gh repo clone "$SITE_REPO" build/site_repo -- -q --depth 1;;
esac
mkdir -p build/site_releases
[ ! -d "build/site_repo/$SITE_DIR/releases" ] || cp -R "build/site_repo/$SITE_DIR/releases/." build/site_releases/
cp -R build/site_releases build/site_releases_before
"$PY" tools/release_key.py apps build/site_releases/releases.json      # (the one for a browser goes out with the site)
"$PY" tools/release_list.py add build/site_releases "$V" ${NOTES:+--notes "$NOTES"} --date "$(printf '%s\n' "$REL" | head -1)" --tag "$T"
"$PY" tools/release_key.py sign build/site_releases/releases.json
"$PY" tools/release_list.py check build/site_releases --before build/site_releases_before
cd build/site_repo
# (as whoever made the site's last commit: this computer's address may be one for something else)
git config user.name "$(git log -1 --format=%an)"
git config user.email "$(git log -1 --format=%ae)"
rm -rf "./$SITE_DIR"
mkdir -p "$SITE_DIR"
cp -R ../installer_pages/. "$SITE_DIR/"
cp -R "../../$APP" "$SITE_DIR/app"                      # (the app in a browser, its button on the page)
cp -R ../site_releases "$SITE_DIR/releases"
rm -f "$SITE_DIR/.nojekyll"                              # (it counts only at the top)
touch .nojekyll
[ -z "$OLD_DIR" ] || "$PY" ../../tools/forward_site.py . "$SITE_DIR" "$OLD_DIR"
git add -A
if git diff --cached --quiet; then
    echo "$SITE_REPO has this site for $R already"
else
    git commit -q -m "SPOOL-8 $R (from $SHA)"
    git push -q origin HEAD
    echo "pushed the site for $R to $SITE_REPO, in $SITE_DIR/"
fi
