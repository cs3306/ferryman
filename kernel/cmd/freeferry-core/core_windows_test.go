package main

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

func TestWindowsOutput(t *testing.T) {
	if os.Getenv("FREEFERRY_TEST_OUTPUT") == "1" {
		oldOut, oldErr := os.Stdout, os.Stderr
		out := protocolOutput()
		if out == nil {
			os.Exit(2)
		}
		for _, f := range []*os.File{oldOut, oldErr, os.Stdout, os.Stderr} {
			f.WriteString("unexpected")
		}
		for _, id := range []uint32{windows.STD_OUTPUT_HANDLE, windows.STD_ERROR_HANDLE} {
			h, err := windows.GetStdHandle(id)
			var n uint32
			if err != nil || windows.WriteFile(h, []byte("unexpected"), &n, nil) != nil {
				os.Exit(3)
			}
		}
		out.WriteString("protocol\n")
		os.Exit(0)
	}
	cmd := exec.Command(os.Args[0], "-test.run=^TestWindowsOutput$")
	cmd.Env = append(os.Environ(), "FREEFERRY_TEST_OUTPUT=1")
	if data, err := cmd.CombinedOutput(); err != nil || string(data) != "protocol\n" {
		t.Fatal("标准流隔离失败")
	}
}

func TestWindowsWindow(t *testing.T) {
	end, wake, changes := make(chan struct{}, 1), make(chan struct{}, 1), make(chan struct{}, 1)
	send := user32.NewProc("SendMessageW")
	for range 2 {
		w := startWindow(func() { notify(end) }, wake, changes)
		if w == nil {
			t.Fatal("无法创建窗口")
		}
		visible, _, _ := user32.NewProc("IsWindowVisible").Call(w.hwnd)
		parent, _, _ := user32.NewProc("GetParent").Call(w.hwnd)
		send.Call(w.hwnd, wmClose, 0, 0)
		ok, _, _ := send.Call(w.hwnd, wmQueryEndSession, 0, 0)
		send.Call(w.hwnd, wmEndSession, 0, 0)
		if visible != 0 || parent != 0 || ok != 1 || len(end) != 0 {
			w.close()
			t.Fatal("隐藏窗口或取消注销")
		}
		send.Call(w.hwnd, wmPowerBroadcast, resumeAutomatic, 0)
		send.Call(w.hwnd, wmEndSession, 1, 0)
		w.close()
		if valid, _, _ := user32.NewProc("IsWindow").Call(w.hwnd); valid != 0 || len(wake) != 1 || len(end) != 1 {
			t.Fatal("窗口通知或销毁失败")
		}
		<-wake
		<-end
	}
}

func TestWindowsSystemRead(t *testing.T) {
	if unsafe.Sizeof(rasEntryName{}) != 1048 || unsafe.Sizeof(connOptions{}) != 64 || unsafe.Sizeof(optionList{}) != 32 ||
		unsafe.Sizeof(windowClass{}) != 72 || unsafe.Sizeof(windowMessage{}) != 48 {
		t.Fatal("amd64 结构体布局")
	}
	p := localProxy()
	if !filepath.IsAbs(p.dir) || filepath.Base(p.dir) != "FreeFerry" {
		t.Fatal("本地数据目录")
	}
	names, err := p.cmd.services(t.Context())
	if err != nil || !names["LAN"] {
		t.Fatal("枚举连接")
	}
	for name := range names {
		if _, err := p.cmd.read(t.Context(), name); err != nil {
			t.Fatal("查询 WinINET 设置")
		}
	}
	stop := watchRoutes(make(chan struct{}, 1))
	defer stop()
	if _, err := currentRoutes(); err != nil {
		t.Fatal("读取路由表")
	}
}

func TestWindowsRejectHardLink(t *testing.T) {
	dir := t.TempDir()
	file, link := filepath.Join(dir, "file"), filepath.Join(dir, "proxy.lock")
	if os.WriteFile(file, []byte("{}"), 0600) != nil || os.Link(file, link) != nil {
		t.Skip("文件系统不支持硬链接")
	}
	for _, open := range []func(string) (*os.File, error){openSnapshot, lockProxy} {
		if f, err := open(link); err == nil {
			f.Close()
			t.Fatal("不应打开硬链接")
		}
	}
}

func TestWindowsPhonebook(t *testing.T) {
	root := t.TempDir()
	dir := filepath.Join(root, "Microsoft", "Network", "Connections", "Pbk")
	for _, change := range []func() error{
		func() error { return os.MkdirAll(dir, 0700) },
		func() error { return os.WriteFile(filepath.Join(dir, "rasphone.pbk"), nil, 0600) },
	} {
		h, err := phonebookWatch(root)
		if err != nil {
			t.Fatal("无法订阅临时目录")
		}
		err = change()
		id, waitErr := windows.WaitForSingleObject(h, 2000)
		windows.FindCloseChangeNotification(h)
		if err != nil || waitErr != nil || id != windows.WAIT_OBJECT_0 {
			t.Fatal("没有收到拨号簿变更通知")
		}
	}
}

func readRunOnce() (string, error) {
	key, err := registry.OpenKey(registry.CURRENT_USER, runOnceKey, registry.QUERY_VALUE)
	if err != nil {
		return "", err
	}
	defer key.Close()
	value, _, err := key.GetStringValue("FreeFerry")
	return value, err
}

func TestWindowsLiveProxy(t *testing.T) {
	if os.Getenv("FREEFERRY_LIVE") != "1" {
		t.Skip("仅在明确允许时改动当前用户的代理和 RunOnce")
	}
	p := localProxy()
	runOnce := p.runOnce
	p.runOnce = nil
	if p.load() != nil {
		t.Skip("无法独占系统代理")
	}
	defer p.lock.Close()
	if _, err := os.Lstat(p.path()); !os.IsNotExist(err) {
		t.Skip("已有待恢复记录")
	}
	if _, err := readRunOnce(); !errors.Is(err, registry.ErrNotExist) {
		t.Skip("已有 RunOnce 或无法检查")
	}
	p.runOnce = runOnce
	ctx := context.Background()
	names, err := p.cmd.services(ctx)
	if err != nil {
		t.Fatal("枚举连接")
	}
	before := make(map[string]winSettings)
	for name := range names {
		s, err := p.cmd.read(ctx, name)
		if err != nil {
			t.Fatal("读取原设置")
		}
		before[name] = s
	}
	defer func() {
		if p.Set(ctx, 0) != nil {
			t.Error("还原失败，请检查 proxy-before.json")
		}
		for name, want := range before {
			if s, err := p.cmd.read(ctx, name); err != nil || s != want {
				t.Error("连接未恢复原样")
			}
		}
		if _, err := readRunOnce(); !errors.Is(err, registry.ErrNotExist) {
			t.Error("RunOnce 未删除")
		}
	}()
	if p.Set(ctx, 17890) != nil {
		t.Fatal("设置系统代理")
	}
	exe, _ := os.Executable()
	if v, err := readRunOnce(); err != nil || v != `"`+exe+`" --restore` {
		t.Fatal("RunOnce 命令")
	}
	for name, saved := range before {
		if s, err := p.cmd.read(ctx, name); err != nil || s != saved.local(17890) {
			t.Fatal("代理未生效")
		}
	}
}
