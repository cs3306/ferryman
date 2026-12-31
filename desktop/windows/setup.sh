#!/bin/sh
# ./desktop/windows/setup.sh  编出 Windows 安装包，在 Mac 和 Linux 上也能编。
# 先跑过 kernel/build.sh windows；FREEFERRY_JDK_WINDOWS 指向解开的 JetBrains Runtime（jbrsdk，windows-x64）；要有 makensis
set -e
cd "$(dirname "$0")"
(cd ../.. && "${GRADLE:-./gradlew}" -q :desktop:windowsApp)
build=${FREEFERRY_BUILD:+$FREEFERRY_BUILD/desktop}
app=${build:-$(cd .. && pwd)/build}/windows/FreeFerry
if grep -rqF "$HOME/" "$app"; then echo "应用里带着本机路径，别用" >&2; exit 1; fi
version=$(sed -n 's/.*app-version=//p' "$app/app/FreeFerry.cfg")
out=${app%/*}/FreeFerry-$version-windows-x64.exe
rm -f "$out"
makensis -V2 -INPUTCHARSET UTF8 -DAPP="$app" -DOUT="$out" -DVERSION="$version" -DSIZE="$(du -sk "$app" | cut -f1)" setup.nsi
ls -l "$out"
