#!/bin/bash
# Builds manager/.build/ApksimManager.app and prints its path. Nothing is installed.
# Signed ad hoc; SIGN_IDENTITY="Developer ID Application: ..." signs with that identity instead.
# BUNDLE_ID=... builds one for checks, whose window size, columns and other settings are not the installed app's.
set -euo pipefail
cd "$(dirname "$0")/.."
swift build -c release --product ApksimManager
app=.build/ApksimManager.app
rm -rf "$app"
mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"
cp "$(swift build -c release --show-bin-path)/ApksimManager" "$app/Contents/MacOS/"
swift scripts/make-icon.swift "$app/Contents/Resources/AppIcon.icns"
# The app holds apksim's own code only; a copy of it still carries the licence.
cp ../LICENSE ../NOTICE "$app/Contents/Resources/"
cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>${BUNDLE_ID:-com.thuongtin.apksim.manager}</string>
  <key>CFBundleName</key><string>apksim Manager</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleExecutable</key><string>ApksimManager</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>0.1</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>CFBundleDevelopmentRegion</key><string>vi</string>
  <key>LSMinimumSystemVersion</key><string>15.0</string>
  <key>NSRemovableVolumesUsageDescription</key><string>apksim hoặc file APK của bạn nằm trên ổ đĩa này.</string>
  <key>NSHighResolutionCapable</key><true/>
</dict></plist>
PLIST
if [[ -n "${SIGN_IDENTITY:-}" ]]; then
  codesign --force --options runtime --timestamp=none --sign "$SIGN_IDENTITY" "$app"
else
  codesign --force --sign - "$app"
fi
codesign --verify --strict "$app"
echo "$PWD/$app"
