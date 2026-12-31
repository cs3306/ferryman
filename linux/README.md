# Ferryman（FreeFerry 的 Linux 版）

> ## ⚠️ 非官方项目 / Unofficial
>
> Ferryman **不是 FreeFerry 的官方版本**，是第三方 fork，与 FreeFerry 作者没有从属关系，也没有得到他们的认可。
> This is an independent third-party fork, not affiliated with or endorsed by the FreeFerry authors.
> 官方项目：<https://github.com/freeferry/freeferry-proxy>。问题请在本仓库反馈，不要找 FreeFerry 作者。
> 按 GPL-3.0 发布，保留原作者的版权和许可声明，上游代码的改动都在 git 历史里。

本机常驻程序，带网页界面和命令行。内核是原项目的 Xray-core + mihomo，没有另起炉灶；
这一版在原项目上多做的事：

- **设置可调，默认值只放一处**：本地端口、中国大陆直连、三个 DNS（境外、大陆、解析节点域名用的）、
  测速地址、订阅 User-Agent 都能改。留空就是默认值，界面里灰字显示当前默认。
  默认值在 `kernel/dnsconfig.go`（DNS）和 `kernel/cmd/ferryman/store.go` 的 `defaults()`，代码里没有别处写死。
- **节点逐项填空修改**：订阅或粘贴进来的节点，在网页里按字段一格一格改（服务器、端口、密码、`ws-opts.path` 等），
  不用手改配置文本。保存前内核会检查，通不过不保存。改过的节点标“已改”，随时可以还原成订阅里的样子；
  订阅更新时，改过的节点会保留。
- **可以手动新建节点**：选协议，填各项，不需要订阅。
- **系统代理**：连接时设置 GNOME 系统代理，断开、退出、下次启动时（上次异常退出）自动还原。
  没有 GNOME 时只开本地代理端口，`ferryman env` 会打印环境变量命令。
- 暂时**没有 TUN 全局接管**（需要权限和路由，风险高，留作下一阶段）。

## 编译

需要 Go 1.27（和原项目一样）、`rsync`、`patch`。

```sh
./kernel/build.sh linux            # 产物 kernel/out/ferryman
GOARCH=arm64 ./kernel/build.sh linux
./kernel/build.sh test             # 跑全部内核测试，包含本目录
```

## 使用

```sh
ferryman serve              # 运行主程序（前台）；--start 表示启动时自动连接上次选中的节点
ferryman open               # 用浏览器打开网页界面（自带令牌）
ferryman sub add <订阅链接>  # 添加订阅
ferryman nodes              # 列节点
ferryman test               # 测延迟
ferryman start <名称>        # 连接
ferryman status | stop | get | set <项> <值> | env | help
```

开机自动运行：见 `linux/ferryman.service` 里的安装步骤（用户级 systemd 服务）。

## 安全

- 网页只监听本机回环地址（设置里填别的会被拒绝）；必须带令牌（存在 `~/.config/ferryman/token`，权限 0600）；
  检查 Host 头防 DNS 重绑定；所有写操作要带自定义请求头并检查 Origin，防跨站请求。
- 命令行走权限 0600 的 Unix socket（`$XDG_RUNTIME_DIR/ferryman/ctl.sock`），不开额外端口。
- 订阅链接、节点、令牌存在 `~/.config/ferryman/`（目录 0700，文件 0600），**没有加密**；
  界面和命令行输出里订阅链接只显示域名。不要把这个目录放进公开的备份或仓库。
- 程序不需要 root，也不会请求提权。

## 和上游的关系

本目录和 `kernel/` 里新增的文件（`dnsconfig.go`、`linux_api.go`、`cmd/ferryman/`）以及对
`routing.go`、`session.go`、`build.sh` 的小改动，都按 GPL-3.0 发布，与原项目相同。
对内核的改动只是让 DNS 地址可以从启动选项传入，不传时行为与原来完全一致（Mac、Windows、安卓不受影响）。
第三方组件的许可证见根目录 `NOTICE.md`。
