//go:build linux

// freeferry-linux 是 FreeFerry 的 Linux 版：一个常驻程序，带本机网页界面和命令行。
package main

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"
)

func socketPath(dir string) string {
	if rt := os.Getenv("XDG_RUNTIME_DIR"); rt != "" {
		d := filepath.Join(rt, "freeferry")
		if err := os.MkdirAll(d, 0o700); err == nil {
			return filepath.Join(d, "ctl.sock")
		}
	}
	return filepath.Join(dir, "ctl.sock")
}

func main() {
	args := os.Args[1:]
	cmd := "help"
	if len(args) > 0 {
		cmd, args = args[0], args[1:]
	}
	var err error
	switch cmd {
	case "serve":
		err = serve(args)
	case "help", "-h", "--help":
		fmt.Print(usage)
	default:
		err = cli(cmd, args)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "错误：", err)
		os.Exit(1)
	}
}

func serve(args []string) error {
	autostart := len(args) > 0 && args[0] == "--start"
	dir, err := configDir()
	if err != nil {
		return err
	}
	store, err := openStore(dir)
	if err != nil {
		return err
	}
	token, err := loadToken(dir)
	if err != nil {
		return err
	}
	sock := socketPath(dir)
	if c, err := net.DialTimeout("unix", sock, time.Second); err == nil {
		c.Close()
		return errors.New("已经有一个 freeferry-linux 在运行了")
	}
	os.Remove(sock)
	eng := newEngine(dir)
	app := newApp(store, eng, token)

	old := syscall.Umask(0o177)
	ul, err := net.Listen("unix", sock)
	syscall.Umask(old)
	if err != nil {
		return err
	}
	defer os.Remove(sock)
	st := store.snapshot().Settings
	tl, err := net.Listen("tcp", st.Web)
	if err != nil {
		return fmt.Errorf("网页端口 %s 用不了（%v）。可以先运行 freeferry-linux set web 127.0.0.1:别的端口", st.Web, err)
	}
	h := app.handler()
	servers := []*http.Server{
		{Handler: app.guard(true, h), ReadHeaderTimeout: 10 * time.Second},
		{Handler: app.guard(false, h), ReadHeaderTimeout: 10 * time.Second},
	}
	go servers[0].Serve(tl)
	go servers[1].Serve(ul)
	fmt.Printf("FreeFerry Linux 已启动\n网页：http://%s/  （运行 freeferry-linux open 会带上令牌打开）\n", st.Web)

	if autostart {
		d := store.snapshot()
		if n := d.node(d.Settings.Selected); n != nil {
			if err := eng.Start(*n, d.Settings); err != nil {
				fmt.Fprintln(os.Stderr, "自动连接失败：", err)
			} else {
				fmt.Println("已连接：", n.Name)
			}
		}
	}
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM, syscall.SIGHUP)
	defer stop()
	<-ctx.Done()
	// 先还原系统代理，再关服务。
	eng.Stop()
	shut, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	for _, s := range servers {
		s.Shutdown(shut)
	}
	return nil
}

const usage = `freeferry-linux：FreeFerry 的 Linux 版（本机网页 + 命令行）

  serve [--start]        运行主程序（--start：启动时自动连接上次选中的节点）
  open                   用浏览器打开网页界面（带令牌）
  status                 连接状态
  nodes                  列出节点
  test [名称或编号]      测延迟，不带参数测全部
  start [名称或编号]     连接；不带参数用上次选中的
  stop                   断开并还原系统代理
  sub add <链接> [名称]  添加订阅
  sub refresh            更新全部订阅
  import <文件|->        从文件或标准输入导入节点（订阅内容、节点链接、Clash/sing-box 配置都行）
  get                    显示全部设置
  set <项> <值>          改设置，值写 "" 表示恢复默认；项见 get 的输出
  env                    打印让终端程序走代理的环境变量命令

节点的逐项修改在网页里做。设置和节点保存在 ~/.config/freeferry/，权限 0600。
`
