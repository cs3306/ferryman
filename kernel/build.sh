#!/bin/sh
# ./build.sh        编安卓用的内核，产物 out/kernel.aar
# ./build.sh mac    编 Mac 用的内核程序，产物 out/freeferry-core 和 out/freeferry-helper
# ./build.sh windows  编 Windows 用的内核程序，产物 out/freeferry-core.exe
# ./build.sh linux    编 Linux 版（本机网页 + 命令行），产物 out/freeferry-linux；GOARCH=arm64 可换架构
# ./build.sh test   跑测试
# 都要有 Go。编安卓的还要 JDK、SDK 和 NDK：
#   go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init
#   ANDROID_HOME 指向 SDK；NDK 有好几版时用 ANDROID_NDK_HOME 指定
set -e
cd "$(dirname "$0")"
export PATH="$(go env GOPATH)/bin:$PATH"
here=$PWD

# 换到一个固定的目录里编，编出来的文件不带自己电脑上的路径，别人照着编也对得上
work=/tmp/freeferry-kernel
mkdir -p "$work"
rsync -a --delete --exclude out --exclude third ./ "$work/"
cd "$work"

# 有三个库要打小补丁，补丁都在 patches/
rm -rf third && mkdir third
for lib in xray-core:github.com/xtls/xray-core mihomo:github.com/metacubex/mihomo yaml:gopkg.in/yaml.v2; do
    name=${lib%%:*} module=${lib#*:}
    go mod download "$module"
    cp -R "$(go list -m -f '{{.Dir}}' "$module")" "third/$name"
    chmod -R u+w "third/$name"
    patch -s -p1 -d "third/$name" < "patches/$name.patch"
    go mod edit -replace "$module=./third/$name"
done

# 借来的库里用不到的大件不编进去
tags=with_gvisor,no_tailscale,no_naive,no_easytier,no_zerotier
flags="-s -w -buildid= -checklinkname=0 -X freeferry/kernel.mihomo=$(go list -m -f '{{.Version}}' github.com/metacubex/mihomo | sed 's/^v//')"
if [ "$1" = test ]; then exec go test -tags "$tags" -ldflags="$flags" ./...; fi

mkdir -p "$here/out"
case $1 in
mac) export GOOS=darwin GOARCH=arm64; programs="freeferry-core freeferry-helper" ;;
linux) export GOOS=linux GOARCH=${GOARCH:-amd64}; programs=freeferry-linux ;;
windows) export GOOS=windows GOARCH=amd64; programs=freeferry-core flags="$flags -H windowsgui" ;;
*) programs= ;;
esac
if [ -n "$programs" ]; then
    for name in $programs; do
        out=$here/out/$name$(go env GOEXE)
        rm -f "$out"
        CGO_ENABLED=0 go build -buildvcs=false -tags "$tags" -trimpath -ldflags="$flags" -o "$out" "./cmd/$name"
        if strings "$out" | grep -qF "$HOME/"; then echo "产物里带着本机路径，别用" >&2; exit 1; fi
        ls -l "$out"
    done
    exit
fi

out=$here/out/kernel.aar
export CGO_CFLAGS="-O2 -ffile-prefix-map=$HOME=/ -ffile-prefix-map=$work=/kernel"
gomobile bind -target=android/arm,android/arm64 -androidapi 26 -javapkg=app.freeferry \
    -tags "$tags" -trimpath -ldflags="$flags" -o "$out" .
rm -f "${out%.aar}-sources.jar"
if unzip -p "$out" | strings | grep -qF "$HOME/"; then echo "产物里带着本机路径，别用" >&2; exit 1; fi
ls -l "$out"
