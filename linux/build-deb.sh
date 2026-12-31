#!/bin/sh
# 打 Linux 版的 .deb：./linux/build-deb.sh [amd64|arm64]，产物 out/freeferry-linux_<版本>_<架构>.deb
# 先要有 kernel/out/freeferry-linux（./kernel/build.sh linux，arm64 用 GOARCH=arm64 编）。
set -e
umask 022
arch=${1:-amd64}
cd "$(dirname "$0")/.."
version=$(sed -n 's/^app.version=//p' gradle.properties)+linux1
bin=kernel/out/freeferry-linux
[ -x "$bin" ] || { echo "先运行 ./kernel/build.sh linux" >&2; exit 1; }
case $(file -b "$bin") in
*x86-64*) built=amd64 ;; *aarch64*|*ARM\ aarch64*) built=arm64 ;; *) built=unknown ;;
esac
[ "$built" = "$arch" ] || { echo "kernel/out/freeferry-linux 是 $built 的，不是 $arch" >&2; exit 1; }

root=$(mktemp -d); chmod 755 "$root"
trap 'rm -rf "$root"' EXIT
install -Dm755 "$bin" "$root/usr/bin/freeferry-linux"
install -Dm644 linux/freeferry.service "$root/usr/lib/systemd/user/freeferry.service"
sed -i 's|%h/.local/bin/freeferry-linux|/usr/bin/freeferry-linux|' "$root/usr/lib/systemd/user/freeferry.service"
sed -i '/^# 安装：/,/^#   systemctl/d' "$root/usr/lib/systemd/user/freeferry.service"
doc=$root/usr/share/doc/freeferry-linux
install -Dm644 linux/README.md "$doc/README.md"
install -Dm644 NOTICE.md "$doc/NOTICE.md"
# 只带内核和数据用到的许可证，界面库（字体、Skia、国旗图标）不在 Linux 版里。
mkdir -p "$doc/licenses"
for f in licenses/*; do
    case $(basename "$f") in inter.txt|skia.txt|circle-flags.txt|source-han-sans.txt) continue ;; esac
    install -m644 "$f" "$doc/licenses/"
done
mkdir -p "$root/usr/share/applications"
cat > "$root/usr/share/applications/freeferry.desktop" <<D
[Desktop Entry]
Type=Application
Name=FreeFerry
Comment=代理客户端（本机网页界面）
Exec=/usr/bin/freeferry-linux open
Icon=network-vpn
Terminal=false
Categories=Network;
D
cat > "$doc/copyright" <<C
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: FreeFerry
Source: https://github.com/freeferry/freeferry-proxy

Files: *
Copyright: FreeFerry 作者及贡献者
License: GPL-3+
 本软件按 GNU 通用公共许可证第 3 版发布。完整文本见 /usr/share/common-licenses/GPL-3。
 对应源码：上面的 Source 地址，以及本包作者发布的 Linux 版分支（linux/ 与 kernel/cmd/freeferry-linux）。
 第三方组件及其许可证见同目录的 NOTICE.md 和 licenses/。
C
install -Dm644 /dev/null "$doc/changelog.Debian"
printf 'freeferry-linux (%s) unstable; urgency=medium\n\n  * Linux 版：本机网页和命令行、DNS 可配置、节点逐项编辑。\n\n -- FreeFerry Linux <noreply@invalid>  %s\n' "$version" "$(date -R)" | gzip -9n > "$doc/changelog.Debian.gz"
rm -f "$doc/changelog.Debian"
mkdir -p "$root/DEBIAN"
size=$(du -sk "$root" | cut -f1)
cat > "$root/DEBIAN/control" <<C
Package: freeferry-linux
Version: $version
Section: net
Priority: optional
Architecture: $arch
Installed-Size: $size
Maintainer: FreeFerry Linux <noreply@invalid>
Homepage: https://github.com/freeferry/freeferry-proxy
Description: FreeFerry 代理客户端（Linux 版，本机网页和命令行）
 基于 Xray-core 和 mihomo 内核。支持订阅、节点逐项编辑、DNS 可配置，
 连接时设置 GNOME 系统代理并在断开时还原。程序不需要 root。
 静态编译，没有额外依赖。
C
cat > "$root/DEBIAN/postinst" <<'C'
#!/bin/sh
set -e
if [ "$1" = configure ]; then
    echo "FreeFerry 已安装。运行 freeferry-linux serve 启动，或用户级服务自启：systemctl --user enable --now freeferry"
fi
C
chmod 755 "$root/DEBIAN/postinst"
mkdir -p out
dpkg-deb --root-owner-group -Zxz -z9 --build "$root" "out/freeferry-linux_${version}_${arch}.deb"
ls -l out/freeferry-linux_*_${arch}.deb
