#!/bin/sh
# 打 Linux 版的 .deb：./linux/build-deb.sh [amd64|arm64]，产物 out/ferryman_<版本>_<架构>.deb
# 先要有 kernel/out/ferryman（./kernel/build.sh linux，arm64 用 GOARCH=arm64 编）。
set -e
umask 022
arch=${1:-amd64}
cd "$(dirname "$0")/.."
version=0.1.0
bin=kernel/out/ferryman
[ -x "$bin" ] || { echo "先运行 ./kernel/build.sh linux" >&2; exit 1; }
case $(file -b "$bin") in
*x86-64*) built=amd64 ;; *aarch64*|*ARM\ aarch64*) built=arm64 ;; *) built=unknown ;;
esac
[ "$built" = "$arch" ] || { echo "kernel/out/ferryman 是 $built 的，不是 $arch" >&2; exit 1; }

root=$(mktemp -d); chmod 755 "$root"
trap 'rm -rf "$root"' EXIT
install -Dm755 "$bin" "$root/usr/bin/ferryman"
install -Dm644 linux/ferryman.service "$root/usr/lib/systemd/user/ferryman.service"
sed -i 's|%h/.local/bin/ferryman|/usr/bin/ferryman|' "$root/usr/lib/systemd/user/ferryman.service"
sed -i '/^# 安装：/,/^#   systemctl/d' "$root/usr/lib/systemd/user/ferryman.service"
doc=$root/usr/share/doc/ferryman
install -Dm644 linux/README.md "$doc/README.md"
install -Dm644 NOTICE.md "$doc/NOTICE.md"
# 只带内核和数据用到的许可证，界面库（字体、Skia、国旗图标）不在 Linux 版里。
mkdir -p "$doc/licenses"
for f in licenses/*; do
    case $(basename "$f") in inter.txt|skia.txt|circle-flags.txt|source-han-sans.txt) continue ;; esac
    install -m644 "$f" "$doc/licenses/"
done
mkdir -p "$root/usr/share/applications"
cat > "$root/usr/share/applications/ferryman.desktop" <<D
[Desktop Entry]
Type=Application
Name=Ferryman
Comment=代理客户端（本机网页界面，基于 FreeFerry）
Exec=/usr/bin/ferryman open
Icon=network-vpn
Terminal=false
Categories=Network;
D
cat > "$doc/copyright" <<C
Format: https://www.debian.org/doc/packaging-manuals/copyright-format/1.0/
Upstream-Name: FreeFerry
Upstream-Contact: https://github.com/freeferry/freeferry-proxy/issues
Source: https://github.com/cs3306/ferryman

Files: *
Copyright: FreeFerry 作者及贡献者（上游）
 Ferryman 贡献者（Linux 版部分）
License: GPL-3+
 本软件按 GNU 通用公共许可证第 3 版发布。完整文本见 /usr/share/common-licenses/GPL-3。
 对应源码：上面的 Source 地址（含上游 FreeFerry 的全部代码，以及 linux/ 与 kernel/cmd/ferryman 里的 Linux 版部分）。
 第三方组件及其许可证见同目录的 NOTICE.md 和 licenses/。
C
install -Dm644 /dev/null "$doc/changelog.Debian"
printf 'ferryman (%s) unstable; urgency=medium\n\n  * Linux 版：本机网页和命令行、DNS 可配置、节点逐项编辑。\n\n -- cs3306 <cs3306@users.noreply.github.com>  %s\n' "$version" "$(date -R)" | gzip -9n > "$doc/changelog.Debian.gz"
rm -f "$doc/changelog.Debian"
mkdir -p "$root/DEBIAN"
size=$(du -sk "$root" | cut -f1)
cat > "$root/DEBIAN/control" <<C
Package: ferryman
Version: $version
Section: net
Priority: optional
Architecture: $arch
Installed-Size: $size
Maintainer: cs3306 <cs3306@users.noreply.github.com>
Homepage: https://github.com/cs3306/ferryman
Description: Ferryman，基于 FreeFerry 的代理客户端（Linux 版，非官方）
 基于 Xray-core 和 mihomo 内核。支持订阅、节点逐项编辑、DNS 可配置，
 连接时设置 GNOME 系统代理并在断开时还原。程序不需要 root。
 静态编译，没有额外依赖。
C
cat > "$root/DEBIAN/postinst" <<'C'
#!/bin/sh
set -e
if [ "$1" = configure ]; then
    echo "Ferryman 已安装。运行 ferryman serve 启动，或用户级服务自启：systemctl --user enable --now ferryman"
fi
C
chmod 755 "$root/DEBIAN/postinst"
mkdir -p out
dpkg-deb --root-owner-group -Zxz -z9 --build "$root" "out/ferryman_${version}_${arch}.deb"
ls -l out/ferryman_*_${arch}.deb
