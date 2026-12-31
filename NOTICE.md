# 用到的开源作品

FreeFerry 以 [GPL-3.0](LICENSE) 发布。下面这些作品各按自己的许可证使用，版权归原作者，许可证全文在 [licenses](licenses) 目录。GPL-3.0 见 [LICENSE](LICENSE)。

## 内核

| 作品 | 用在哪里 | 许可证 |
|---|---|---|
| [Xray-core](https://github.com/XTLS/Xray-core) | 代理内核，改动见 `kernel/patches/xray-core.patch` | MPL-2.0 |
| [mihomo](https://github.com/MetaCubeX/mihomo) | TUIC、AnyTLS、ShadowsocksR 等出口，改动见 `kernel/patches/mihomo.patch` | GPL-3.0 |
| [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) | `fetch.go`、`probe.go`、`session.go` 的部分写法 | LGPL-3.0 |
| [yaml](https://github.com/go-yaml/yaml) | 读 Clash 配置，改动见 `kernel/patches/yaml.patch` | Apache-2.0 |

其余 Go 依赖见 `kernel/go.mod`。

## 数据

| 作品 | 用在哪里 | 许可证 |
|---|---|---|
| [domain-list-community](https://github.com/v2fly/domain-list-community) | 中国大陆域名表，只取 `cn` 一类 | MIT |
| [v2fly/geoip](https://github.com/v2fly/geoip) | 中国大陆和内网的 IP 段 | CC BY-SA 4.0 |

## 界面

| 作品 | 用在哪里 | 许可证 |
|---|---|---|
| [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform)、[Kotlin](https://github.com/JetBrains/kotlin) | 界面和语言 | Apache-2.0 |
| [AndroidX](https://github.com/androidx/androidx) | 相机等系统组件 | Apache-2.0 |
| [Skiko](https://github.com/JetBrains/skiko)、[Skia](https://skia.org) | 电脑版画界面 | Apache-2.0、BSD-3-Clause |
| [Eclipse Temurin](https://adoptium.net) | Mac 版自带的 Java 运行环境，许可证在应用的 `Contents/runtime/Contents/Home/legal` 里 | GPL-2.0，带 Classpath 例外 |
| [JetBrains Runtime](https://github.com/JetBrains/JetBrainsRuntime) | Windows 版自带的 Java 运行环境和启动程序，许可证在安装目录的 `runtime/legal` 里 | GPL-2.0，带 Classpath 例外 |
| [JSON-java](https://github.com/stleary/JSON-java) | 电脑版读写 JSON | 公有领域 |
| [ZXing](https://github.com/zxing/zxing) | 二维码 | Apache-2.0 |
| [circle-flags](https://github.com/HatScripts/circle-flags) | 地区旗帜 | MIT |
| [Inter](https://github.com/rsms/inter)、[思源黑体](https://github.com/adobe-fonts/source-han-sans) | 合成并裁剪为 FreeFerry Sans | SIL OFL 1.1 |
