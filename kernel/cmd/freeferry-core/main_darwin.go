package main

import (
	"context"
	"os"
	"os/signal"
	"path/filepath"

	"golang.org/x/sys/unix"
)

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), unix.SIGTERM, unix.SIGINT, unix.SIGHUP)
	defer stop()
	// 库可能已保存原来的 os.Stdout，直接重定向文件描述符。
	fd, err := unix.FcntlInt(1, unix.F_DUPFD_CLOEXEC, 3)
	if err != nil {
		return
	}
	out := os.NewFile(uintptr(fd), "protocol")
	defer out.Close()
	null, err := os.OpenFile(os.DevNull, os.O_WRONLY, 0)
	if err != nil {
		return
	}
	defer null.Close()
	if unix.Dup2(int(null.Fd()), 1) != nil || unix.Dup2(int(null.Fd()), 2) != nil {
		return
	}

	proxy := &macProxy{cmd: networksetup, primary: command(networksetup).primary}
	if home, err := os.UserHomeDir(); err == nil {
		proxy.dir = filepath.Join(home, "Library", "Application Support", "FreeFerry")
	}
	serve(ctx, os.Stdin, out, proxy, watchNetwork, localHelper())
}
