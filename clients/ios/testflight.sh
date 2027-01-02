#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# Build the iPhone app, sign it with your team and upload it to App Store Connect, for TestFlight.
#   clients/ios/testflight.sh             build and upload
#   clients/ios/testflight.sh --build     only build and sign: build/testflight/Spool8.xcarchive
# It takes the Apple Developer Program, its account in Xcode (Settings -> Accounts), its team in Local.xcconfig, and the app's
# entry in App Store Connect. The version is Config.xcconfig's; App Store Connect's next build number is taken if that one is used.
set -e
cd "$(dirname "$0")"
WORK="$PWD/build/testflight"
grep -q '^DEVELOPMENT_TEAM *= *[A-Z0-9]' Local.xcconfig 2>/dev/null || { echo "no team in Local.xcconfig (README.md, Build)"; exit 1; }
"${PYTHON:-python3}" ../../tools/release_key.py apps     # (the releases that this app will take)
rm -rf "$WORK"
mkdir -p "$WORK"

run() {                                                 # (its log only when it fails)
    log="$WORK/$1.log"; shift
    xcodebuild "$@" -allowProvisioningUpdates > "$log" 2>&1 || { grep -E "error:|\*\* " "$log" | sort -u || tail -40 "$log"; echo "log: $log"; exit 1; }
}
xcodegen --quiet
run archive -project Spool8.xcodeproj -scheme Spool8 -configuration Release -destination "generic/platform=iOS" \
    -derivedDataPath build/derived -archivePath "$WORK/Spool8.xcarchive" archive
APP="$WORK/Spool8.xcarchive/Products/Applications/Spool8.app"
[ -f "$APP/PrivacyInfo.xcprivacy" ] || { echo "no PrivacyInfo.xcprivacy in the app: App Store Connect refuses it"; exit 1; }
echo "built $(plutil -extract CFBundleIdentifier raw "$APP/Info.plist") $(plutil -extract CFBundleShortVersionString raw "$APP/Info.plist") ($(plutil -extract CFBundleVersion raw "$APP/Info.plist"))"
[ "$1" != --build ] || exit 0

cat > "$WORK/export.plist" <<'P'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
	<key>method</key><string>app-store-connect</string>
	<key>destination</key><string>upload</string>
	<key>signingStyle</key><string>automatic</string>
	<key>manageAppVersionAndBuildNumber</key><true/>
</dict></plist>
P
run upload -exportArchive -archivePath "$WORK/Spool8.xcarchive" -exportOptionsPlist "$WORK/export.plist" -exportPath "$WORK/export"
echo "uploaded: it shows in App Store Connect -> TestFlight once Apple has processed it"
