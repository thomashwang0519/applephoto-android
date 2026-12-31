#!/bin/zsh
set -euo pipefail

cd "$(dirname "$0")"
if [[ -d "/Applications/Xcode.app/Contents/Developer" ]]; then
    export DEVELOPER_DIR="/Applications/Xcode.app/Contents/Developer"
fi
xcrun swift build -c release

APP_DIR="build/MacPhotosServer.app/Contents"
mkdir -p "$APP_DIR/MacOS" "$APP_DIR/Resources"
cp ".build/release/MacPhotosServer" "$APP_DIR/MacOS/MacPhotosServer"
cp "Sources/MacPhotosServer/Info.plist" "$APP_DIR/Info.plist"
chmod +x "$APP_DIR/MacOS/MacPhotosServer"

# Ad-hoc codesign so macOS TCC consistently remembers Photo Library permissions across launches
codesign --force --deep --sign - "build/MacPhotosServer.app"

echo "Built: $(pwd)/build/MacPhotosServer.app"
