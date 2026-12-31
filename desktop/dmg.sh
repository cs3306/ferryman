#!/bin/sh
# ./desktop/dmg.sh  编出 FreeFerry.dmg。先跑过 kernel/build.sh mac，还要有 uv（用来取 dmgbuild）
set -e
cd "$(dirname "$0")"
here=$PWD
(cd .. && "${GRADLE:-./gradlew}" -q :desktop:createDistributable)
build=${FREEFERRY_BUILD:+$FREEFERRY_BUILD/desktop}
app=${build:-$here/build}/compose/binaries/main/app/FreeFerry.app
codesign --verify --deep --strict "$app"
if grep -rqF "$HOME/" "$app"; then echo "应用里带着本机路径，别用" >&2; exit 1; fi
version=$(/usr/libexec/PlistBuddy -c "Print CFBundleShortVersionString" "$app/Contents/Info.plist")
out=${app%/app/*}/FreeFerry-$version-mac-arm64.dmg
rm -f "$out"
uvx dmgbuild@1.6.5 -s dmg/settings.py -D app="$app" -D here="$here/dmg" FreeFerry "$out" > /dev/null 2>&1
# 从 dmg 里再验一遍签名：坏了的话，别人下载后会看到「已损坏」
mount=$(mktemp -d)
hdiutil attach -quiet -nobrowse -readonly -mountpoint "$mount" "$out" 2> /dev/null
codesign --verify --deep --strict "$mount/FreeFerry.app" && good=1 || good=
hdiutil detach -quiet "$mount" 2> /dev/null
[ "$good" ] || { rm -f "$out"; exit 1; }
ls -l "$out"
