# Ferryman

> ## ⚠️ 这是非官方项目 / Unofficial fork
>
> **Ferryman 不是 FreeFerry 的官方版本。** 它是 [FreeFerry](https://github.com/freeferry/freeferry-proxy) 的第三方 fork，
> 与 FreeFerry 作者**没有任何从属关系，也没有得到他们的认可或授权**。
> 想用官方版本，请去上游仓库：<https://github.com/freeferry/freeferry-proxy>。
>
> **This is NOT the official FreeFerry.** It is an independent third-party fork, not affiliated with, endorsed by,
> or supported by the FreeFerry authors. Official project: <https://github.com/freeferry/freeferry-proxy>.
>
> - 本仓库在上游基础上新增了 **Linux 版（ferryman）**，见 [linux/README.md](linux/README.md)。
> - 使用本项目遇到的问题，请在**本仓库**的 Issues 反馈，不要去打扰 FreeFerry 的作者。
> - 按 GPL-3.0 发布，保留上游的版权和许可声明，改动记录在 git 历史里。
> - 下面“FreeFerry”开头的部分是**上游原文**，其中的安卓、电视、Mac、Windows 下载链接**指向上游官方发布页**，不是本项目的产物。

---

# FreeFerry

**开源、自由、用爱发电的代理客户端。让更多的人连接到世界。**

网站：**[freeferry.github.io](https://freeferry.github.io)**

FreeFerry 是一条自由的渡船。互联网本来就该通向整个世界，我们希望每个人都能方便地上船，不用花钱，也不用懂技术。

- **开源**：全部代码都在这里，谁都可以查看、修改、自己编译。
- **自由**：不用注册账号，用哪家的订阅、连哪个节点，都由你决定。
- **用爱发电**：不收费，没有广告，不卖节点，也不收集你的数据。

![电脑版](docs/desktop.webp)

## 三步用起来

**第一步：下载。** 点你的设备，直接开始下载。

| 你的设备 | 点这里下载 | 系统要求 |
|---|---|---|
| 安卓手机、平板 | [**下载安卓版**](https://github.com/freeferry/freeferry-proxy/releases/download/v1.0.2/FreeFerry-1.0.2-android.apk) | 64 位，安卓 8.0 以上 |
| 安卓电视、电视盒子、Fire TV | [**下载电视版**](https://github.com/freeferry/freeferry-proxy/releases/download/v1.0.2/FreeFerry-1.0.2-tv.apk) | 安卓 8.0 以上 |
| Mac | [**下载 Mac 版**](https://github.com/freeferry/freeferry-proxy/releases/download/v1.0.2/FreeFerry-1.0.2-mac-arm64.dmg) | Apple 芯片，macOS 12 以上 |
| Windows 电脑 | [**下载 Windows 版**](https://github.com/freeferry/freeferry-proxy/releases/download/v1.0.2/FreeFerry-1.0.2-windows-x64.exe) | 64 位，Windows 10 1809 以上 |

安装时系统弹了提示，不知道怎么点？看下面的[安装说明](#安装说明)。

**第二步：添加订阅。** 复制你的订阅链接，打开 FreeFerry，点「添加订阅」，再点「从剪贴板粘贴」。还没有订阅，可以[自己搭一个](#没有订阅自己搭一个)。

**第三步：点一下圆球。** 变成绿色的「已连接」就好了，再点一下就断开。

![三步：添加订阅、粘贴链接、已连接](docs/steps.webp)

> FreeFerry 只是客户端，不提供节点和订阅。请使用你自己的订阅，并遵守当地法律。

## 安装说明

<details>
<summary><b>安卓手机、平板</b></summary>

1. 下载完点开安装包。
2. 系统会问是否允许安装这个来源的应用，选允许，再点「安装」。
3. 第一次连接时，系统会问是否允许建立 VPN 连接，点「确定」。只问这一次。

</details>

<details>
<summary><b>电视、电视盒子、Fire TV</b></summary>

1. 在电视的应用商店里安装 Downloader。
2. 允许它安装应用。Fire TV 在「设置」的「我的 Fire TV」里，打开「开发者选项」的「安装未知应用」，选 Downloader。没看到「开发者选项」，就在旁边的「关于」里连按七下设备名。
3. 在 Downloader 里输入 `freeferry.github.io`，点「下载电视版」，下载完选安装。
4. 打开 FreeFerry，选「添加订阅」，电视上会出现二维码。手机连同一个 Wi-Fi，扫码后在网页里粘贴订阅链接，点「发送」就好，不用拿遥控器打字。

</details>

<details>
<summary><b>Mac</b></summary>

打开 dmg，把 FreeFerry 拖进「应用程序」。我们没有购买苹果的开发者认证，第一次打开会提示「无法验证」，这样放行一次就好：

1. 在提示里点「完成」，别点「移到废纸篓」。
2. 打开「系统设置」的「隐私与安全性」，往下找到 FreeFerry，点「仍要打开」。
3. 输入开机密码，再点一次「仍要打开」。

关掉窗口后它还在菜单栏的小船图标里，要完全退出就点图标选「退出」。

有些应用不理会系统代理，比如终端里的命令。打开「分流」页的「增强模式」，所有应用就都走代理了。第一次开要输开机密码，装一个很小的系统组件；断开连接后网络设置会还原。不想用了，先关掉增强模式，再点最下面的「移除系统组件」。只想让一个终端窗口走代理，用同一页的「终端命令」。

</details>

<details>
<summary><b>Windows</b></summary>

双击安装包，一路点下去就好，不用管理员权限。我们没有购买代码签名，第一次打开可能会提示「Windows 已保护你的电脑」，点「更多信息」，再点「仍要运行」。

关掉窗口后它还在任务栏右侧的小船图标里，没看到就点一下那里的「^」。左键打开，右键可以断开和退出。卸载在系统设置的「已安装的应用」里，订阅和设置要不要一起删会问你。

</details>

## 没有订阅？自己搭一个

租一台服务器，就能搭出只给自己用的节点。推荐 mack-a 的 [v2ray-agent 八合一脚本](https://github.com/mack-a/v2ray-agent)：开源免费，一条命令安装，跟着菜单选就行。

1. 租一台境外的 Linux 服务器（VPS）。
2. 照着[作者写的搭建教程](https://www.v2ray-agent.com/archives/1680104902581)安装，没有域名也能搭。
3. 把脚本给出的订阅链接粘贴到 FreeFerry，或者用手机扫它的二维码。

协议里的 NaiveProxy，FreeFerry 还不支持，搭的时候选别的。

> v2ray-agent 由 mack-a 独立维护，跟 FreeFerry 没有从属关系。教程里推荐的服务器是作者自己的推荐。

## 常见问题

**订阅链接是什么，去哪里拿？**<br>
是你的代理服务商给你的一串网址，一般在服务商网站的个人页面里，叫「订阅链接」或「复制订阅」。FreeFerry 不提供订阅，也不推荐服务商。会一点命令行的话，可以[自己搭一个](#没有订阅自己搭一个)。

**连不上怎么办？**<br>
先看不用代理时能不能上网。能上网，就到「节点」页点「延迟测试」，换一个有数字的节点。全部超时的话，在「设置」里更新一下订阅，再不行就问你的服务商，多半是到期了或者流量用完了。

**打开国内网站变慢了？**<br>
在「分流」页打开「中国大陆网站直连」。

**怎么升级？**<br>
不用再来下载。有新版时应用会提醒你，点「更新」就好，订阅和设置都在。也可以在「设置」的「关于」里手动检查，或者关掉自动检查。

**你们能看到我上了什么网站吗？**<br>
看不到。FreeFerry 没有自己的服务器，你的流量只经过你选的节点。详细的在下面的[隐私](#隐私)里。

**有 iPhone 版吗？**<br>
现在没有。

**遇到问题去哪里说？**<br>
在 [Issues](https://github.com/freeferry/freeferry-proxy/issues) 里告诉我们。截图前请遮住订阅链接和节点地址。

## 能做什么

- **填订阅就能用**：订阅链接、节点链接、二维码、配置文件都认，网页上的「一键导入」也能直接打开。
- **自动选最快的节点**：断了自己重连，当前节点不通会换下一个。也可以手动固定一个。
- **中国大陆网站直连**：国内网站和应用不绕路，一个开关。
- **按应用分流**：全部走代理、只有选中的走、或者选中的不走（安卓）。
- **电脑上常驻菜单栏或任务栏**：开着系统代理，浏览器和大多数应用直接就能用。退出、关机或者意外关掉，原来的代理设置都会还原。
- **Mac 上的增强模式**：接管所有应用的流量，不理会系统代理的应用和终端命令也走代理，不用逐个设置。
- **电视用手机来填**：电视上出二维码，手机扫开网页粘贴链接，不用拿遥控器打字。
- **订阅只存在本机**：加密存放，应用里没有任何统计。

<details>
<summary><b>看看手机和电视的界面</b></summary>

![手机版](docs/phone.webp)

![电视版](docs/tv.webp)

</details>

## 支持的格式和协议

| 订阅格式 | 协议 |
|---|---|
| 通用链接（Base64 或明文） | VLESS（含 Reality、XHTTP、Vision） |
| Clash / mihomo 配置 | VMess、Trojan |
| sing-box 配置 | Shadowsocks（含 2022）、ShadowsocksR |
| SIP008 | Hysteria2、TUIC、AnyTLS、WireGuard |
| | SOCKS5、HTTP |

订阅里用不了的节点会告诉你有几个，不会悄悄漏掉。

## 隐私

- 订阅链接、节点和出口 IP 只存在本机，不写进日志，也不发给我们。订阅加密后存放，钥匙交给系统保管：安卓的安全芯片，Mac 的钥匙串，Windows 的 DPAPI。
- 会联网的只有这几件事：更新你填的订阅，连你选的节点，测延迟和带宽，查出口 IP，每天到本项目的发布页看一次有没有新版（可以关掉，不带任何标识）。
- 新版的信息带签名，下载的安装包要跟签过名的指纹一致才会安装。
- 从剪贴板粘贴、扫码、选文件，都是你点了才读。
- 增强模式的系统组件（`kernel/cmd/freeferry-helper`）只会建一张虚拟网卡、加路由、设 DNS，不能指定别的，也只听安装它的那个用户的。界面和内核都不用管理员身份运行。

## 自己编译

需要 JDK 17 以上、Go 1.27、安卓 SDK 37 和 NDK 29。只编电脑版不需要 NDK。

打包电脑版不能用 Homebrew 装的 JDK，换成 [Temurin](https://adoptium.net) 或 [JetBrains Runtime](https://github.com/JetBrains/JetBrainsRuntime/releases) 25，解开后把 `FREEFERRY_JDK` 设成它的目录（里面有 `bin` 的那一层）。

```sh
# 安卓
go install golang.org/x/mobile/cmd/gomobile@latest && gomobile init
./kernel/build.sh                          # 编内核
./gradlew :phone:assembleRelease :tv:assembleRelease

# Mac
./kernel/build.sh mac
./desktop/dmg.sh

# Windows，在 Mac 和 Linux 上也能编。要有 NSIS，还要下载 JetBrains Runtime 25（jbrsdk，windows-x64）解开
./kernel/build.sh windows
FREEFERRY_JDK_WINDOWS=解开的目录 ./desktop/windows/setup.sh
```

没有设签名钥匙时用调试签名。自己编的没有升级功能，要的话在 `gradle.properties` 里填自己的发布页和公钥。界面不用真机就能看：`./gradlew :common:shots --args="输出目录"`。

代码分五块：`kernel` 是 Go 写的内核，`common` 是各平台共用的界面和逻辑，`phone`、`tv`、`desktop` 是各个安装包的外壳。

## 用到的开源作品

内核以 [Xray-core](https://github.com/XTLS/Xray-core) 为主，TUIC、AnyTLS、ShadowsocksR 由 [mihomo](https://github.com/MetaCubeX/mihomo) 提供。完整清单和许可证见 [NOTICE.md](NOTICE.md)。

## 许可证

[GPL-3.0](LICENSE)
