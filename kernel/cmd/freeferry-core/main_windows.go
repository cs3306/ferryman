package main

import (
	"context"
	"os"
	"syscall"
	"time"

	"golang.org/x/sys/windows"
)

func protocolOutput() *os.File {
	// 先复制管道，再关闭旧的 *os.File。只换全局变量挡不住库初始化时保存的引用。
	var pipe windows.Handle
	null, err := os.OpenFile(os.DevNull, os.O_WRONLY, 0)
	if err != nil {
		return nil
	}
	if stdout := windows.Handle(os.Stdout.Fd()); stdout != 0 && stdout != windows.InvalidHandle {
		process := windows.CurrentProcess()
		if windows.DuplicateHandle(process, stdout, process, &pipe, 0, false, windows.DUPLICATE_SAME_ACCESS) != nil {
			pipe = 0
		}
	}
	h := windows.Handle(null.Fd())
	outErr := windows.SetStdHandle(windows.STD_OUTPUT_HANDLE, h)
	logErr := windows.SetStdHandle(windows.STD_ERROR_HANDLE, h)
	os.Stdout.Close()
	os.Stderr.Close()
	os.Stdout, os.Stderr = null, null
	syscall.Stdout, syscall.Stderr = syscall.Handle(h), syscall.Handle(h)
	windows.Stdout, windows.Stderr = h, h
	if pipe == 0 {
		return nil
	}
	if outErr != nil || logErr != nil {
		windows.CloseHandle(pipe)
		return nil
	}
	return os.NewFile(uintptr(pipe), "protocol")
}

func main() {
	out := protocolOutput()
	if out != nil {
		defer out.Close()
	}
	p := localProxy()
	if len(os.Args) == 2 && os.Args[1] == "--restore" {
		ctx, cancel := context.WithTimeout(context.Background(), restoreLimit)
		defer cancel()
		if p.Set(ctx, 0) != nil && p.lock == nil {
			// 内核正开着。登录时系统已经把这条登记删了，放回去，断电后才还能还原。
			// 等系统处理完这一轮再放，免得又跑一遍。
			time.Sleep(10 * time.Second)
			_ = p.runOnce(true)
		}
		return
	}
	if out == nil || len(os.Args) != 1 {
		return
	}

	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	done := make(chan struct{})
	changes, wake := make(chan struct{}, 1), make(chan struct{}, 1)
	window := startWindow(func() { endSession(stop, done) }, wake, changes)
	if window == nil {
		return
	}
	defer window.close()
	unregister := watchRoutes(changes)
	defer unregister()
	events := networkEvents{changes: changes, wake: wake, read: currentRoutes}
	serve(ctx, os.Stdin, out, p, events.watch, nil)
	close(done)
}
