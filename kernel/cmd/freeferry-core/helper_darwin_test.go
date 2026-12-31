package main

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"freeferry/kernel/internal/helper"
	"freeferry/kernel/internal/uplink"
	"golang.org/x/sys/unix"
)

func socketPair(t *testing.T) (*net.UnixConn, *net.UnixConn) {
	t.Helper()
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM, 0)
	check(t, err)
	end := func(fd int) *net.UnixConn {
		f := os.NewFile(uintptr(fd), "test")
		c, err := net.FileConn(f)
		f.Close()
		check(t, err)
		t.Cleanup(func() { c.Close() })
		return c.(*net.UnixConn)
	}
	return end(fds[0]), end(fds[1])
}

func fakeComponent(t *testing.T, wait bool) (macHelper, *net.UnixConn, <-chan struct{}, <-chan struct{}) {
	client, peer := socketPair(t)
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM, 0)
	check(t, err)
	t.Cleanup(func() { unix.Close(fds[1]) })
	request, done := make(chan struct{}), make(chan struct{})
	go func() {
		defer close(done)
		defer peer.Close()
		defer unix.Close(fds[0])
		peer.SetDeadline(time.Now().Add(10 * time.Second))
		line, err := bufio.NewReader(peer).ReadString('\n')
		if err != nil || line != helper.Open {
			t.Errorf("open %q %v", line, err)
			return
		}
		close(request)
		if !wait {
			_, _, err := peer.WriteMsgUnix([]byte("{\"ok\":\"utun7\"}\n"), unix.UnixRights(fds[0]), nil)
			if err != nil {
				t.Error(err)
				return
			}
		}
		peer.Read(make([]byte, 1))
	}()
	var calls atomic.Int32
	h := macHelper{root: t.TempDir(), dial: func(ctx context.Context, network, path string) (net.Conn, error) {
		if calls.Add(1) != 1 || network != "unix" || path != helper.Socket {
			return nil, unix.EINVAL
		}
		return client, nil
	}}
	return h, peer, request, done
}

func startRequest(t *testing.T, id int, tun bool) string {
	l, err := net.Listen("tcp4", "127.0.0.1:0")
	check(t, err)
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()
	return fmt.Sprintf(`{"id":%d,"do":"start","tun":%t,"port":%d,"proxy":"{\"type\":\"socks5\",\"server\":\"127.0.0.1\",\"port\":1080}"}`, id, tun, port)
}

func startTestSession(t *testing.T, c *client, id, run int, tun bool) {
	t.Helper()
	c.send(startRequest(t, id, tun))
	if line := c.next(); !strings.Contains(line, fmt.Sprintf(`"run":%d`, run)) {
		t.Fatal(line)
	}
}

func TestTunnelLifetime(t *testing.T) {
	for _, end := range []string{"stop", "normal", "lost", "eof", "uninstall"} {
		t.Run(end, func(t *testing.T) {
			h, peer, _, done := fakeComponent(t, false)
			if end == "uninstall" {
				h.path, _ = os.Executable()
				h.prompt = func(ctx context.Context, args ...string) ([]byte, error) {
					if uplink.Active() {
						return nil, unix.EBUSY
					}
					return []byte("ok"), nil
				}
			}
			c := connectHelper(t, &fakeProxy{}, h)
			startTestSession(t, c, 1, 1, true)
			c.send(`{"id":2,"do":"start","port":10500,"tun":true,"proxy":"bad"}`)
			c.want(`{"error":"invalid","id":2}`)
			startTestSession(t, c, 3, 2, true)
			if !uplink.Active() {
				t.Fatal("binding stopped")
			}
			select {
			case <-done:
				t.Fatal("released during switch")
			default:
			}
			switch end {
			case "stop", "uninstall":
				c.send(fmt.Sprintf(`{"id":4,"do":"%s"}`, end))
				c.want(`{"id":4,"ok":true}`)
			case "normal":
				startTestSession(t, c, 4, 3, false)
			case "lost":
				peer.Close()
				c.want(`{"event":"stopped","run":2}`)
				c.send(`{"id":4,"do":"running"}`)
				c.want(`{"id":4,"ok":false}`)
			case "eof":
				c.close()
			}
			await(t, done)
			if uplink.Active() {
				t.Fatal("binding leaked")
			}
		})
	}
}

func TestTunnelCancel(t *testing.T) {
	h, _, request, done := fakeComponent(t, true)
	c := connectHelper(t, &fakeProxy{}, h)
	c.send(startRequest(t, 1, true))
	await(t, request)
	c.send(`{"id":2,"do":"cancel","of":1}`)
	lines := []string{c.next(), c.next()}
	slices.Sort(lines)
	if !slices.Equal(lines, []string{`{"error":"canceled","id":1}`, `{"id":2,"ok":true}`}) {
		t.Fatal(lines)
	}
	await(t, done)
	if uplink.Active() {
		t.Fatal("still held")
	}
}

func TestTunnelOpenFailure(t *testing.T) {
	h := macHelper{root: t.TempDir(), dial: func(context.Context, string, string) (net.Conn, error) { return nil, unix.ENOENT }}
	c := connectHelper(t, &fakeProxy{}, h)
	c.send(`{"id":1,"do":"helper"}`)
	c.want(`{"id":1,"ok":{"installed":false}}`)
	c.send(startRequest(t, 2, true))
	c.want(`{"error":"tun","id":2}`)
	c.send(`{"id":3,"do":"install"}`)
	c.want(`{"error":"helper","id":3}`)

	h, _, _, done := fakeComponent(t, false)
	c = connectHelper(t, &fakeProxy{}, h)
	c.send(`{"id":1,"do":"start","port":10500,"tun":true,"proxy":"bad"}`)
	c.want(`{"error":"invalid","id":1}`)
	await(t, done)
	if uplink.Active() {
		t.Fatal("failed start leaked tunnel")
	}
}

func TestReceiveRights(t *testing.T) {
	for _, test := range []struct {
		line   string
		copies int
	}{
		{`{"error":"busy"}`, 0}, {`{"ok":"utun7"}`, 0}, {`{"ok":"utun7"}`, 2}, {`{"ok":"utun;"}`, 1}, {`{"error":"version"}`, 1},
	} {
		c, p := socketPair(t)
		r, w, err := os.Pipe()
		check(t, err)
		var rights []byte
		if test.copies > 0 {
			rights = unix.UnixRights(slices.Repeat([]int{int(w.Fd())}, test.copies)...)
		}
		_, _, err = p.WriteMsgUnix([]byte(test.line+"\n"), rights, nil)
		check(t, err)
		p.Close()
		w.Close()
		f, err := receiveTun(c)
		if err == nil || f != nil {
			t.Fatal(test)
		}
		r.SetReadDeadline(time.Now().Add(time.Second))
		if _, err := r.Read(make([]byte, 1)); err != io.EOF {
			t.Fatal("leaked fd", err)
		}
		r.Close()
	}
}

func TestHelperFiles(t *testing.T) {
	root := t.TempDir()
	h := macHelper{root: root, path: filepath.Join(root, "带 空格'\"", "freeferry-helper")}
	prog, plist := filepath.Join(root, helper.Program), filepath.Join(root, helper.Plist)
	write := func(name, s string, mode os.FileMode) {
		check(t, os.MkdirAll(filepath.Dir(name), 0755))
		check(t, os.WriteFile(name, []byte(s), mode))
		check(t, os.Chmod(name, mode))
	}
	write(h.path, "version1", 0755)
	write(prog, "version1", 0755)
	write(plist, helper.Config(os.Getuid()), 0644)
	matches := func() bool { return h.matches(os.Getuid(), os.Getgid()) }
	if !matches() || h.matches(os.Getuid()+1, os.Getgid()) {
		t.Fatal("owner")
	}
	write(prog, "version2", 0755)
	if matches() {
		t.Fatal("wrong binary")
	}
	write(prog, "version1", 0755)
	write(plist, helper.Config(os.Getuid()+1), 0644)
	if matches() {
		t.Fatal("wrong config")
	}
	write(plist, helper.Config(os.Getuid()), 0644)
	check(t, os.Remove(prog))
	check(t, os.Symlink(h.path, prog))
	if matches() {
		t.Fatal("symlink")
	}
}

func TestAdminPrompt(t *testing.T) {
	h := macHelper{root: t.TempDir()}
	h.path = filepath.Join(h.root, "带 空格'\"; 标点")
	check(t, os.WriteFile(h.path, []byte("test"), 0755))
	started, release := make(chan struct{}), make(chan struct{})
	h.prompt = func(ctx context.Context, args ...string) ([]byte, error) {
		if args[0] != "-e" || !strings.Contains(args[1], "quoted form of") || strings.Contains(args[1], h.path) || args[2] != h.path {
			t.Error("unsafe argv")
		}
		if args[3] == "install" {
			close(started)
			if !slices.Equal(args[4:], []string{"FreeFerry 的增强模式要安装一个系统组件，用来接管这台电脑的网络。", strconv.Itoa(os.Getuid())}) {
				t.Error(args)
			}
			select {
			case <-release:
			case <-ctx.Done():
			}
			return []byte("canceled\n"), nil
		}
		if !slices.Equal(args[3:], []string{"uninstall", "FreeFerry 要移除增强模式的系统组件。"}) {
			t.Error(args)
		}
		return nil, errors.New("private")
	}
	c := connectHelper(t, &fakeProxy{}, h)
	c.send(`{"id":1,"do":"install"}`)
	await(t, started)
	c.send(`{"id":2,"do":"stop"}`)
	c.want(`{"id":2,"ok":true}`)
	close(release)
	c.want(`{"error":"canceled","id":1}`)
	c.send(`{"id":3,"do":"uninstall"}`)
	c.want(`{"error":"helper","id":3}`)
}

func TestUninstallCancel(t *testing.T) {
	h, _, _, done := fakeComponent(t, false)
	h.path, _ = os.Executable()
	entered := make(chan struct{})
	h.prompt = func(ctx context.Context, _ ...string) ([]byte, error) {
		close(entered)
		<-ctx.Done()
		return nil, ctx.Err()
	}
	c := connectHelper(t, &fakeProxy{}, h)
	startTestSession(t, c, 1, 1, true)
	c.send(`{"id":2,"do":"uninstall"}`)
	await(t, entered)
	await(t, done)
	c.send(`{"id":3,"do":"running"}`)
	c.want(`{"id":3,"ok":false}`)
	c.send(startRequest(t, 4, true))
	c.want(`{"error":"tun","id":4}`)
	startTestSession(t, c, 5, 2, false)
	c.send(`{"id":6,"do":"cancel","of":2}`)
	replies := []string{c.next(), c.next()}
	slices.Sort(replies)
	if !slices.Equal(replies, []string{`{"error":"canceled","id":2}`, `{"id":6,"ok":true}`}) {
		t.Fatal(replies)
	}
	c.send(`{"id":7,"do":"running"}`)
	c.want(`{"id":7,"ok":true}`)
}

func TestHelperPanic(t *testing.T) {
	h := macHelper{dial: func(context.Context, string, string) (net.Conn, error) { panic("private") }}
	c := connectHelper(t, &fakeProxy{}, h)
	c.send(startRequest(t, 1, true))
	c.want(`{"error":"invalid","id":1}`)
	c.send(`{"id":2,"do":"running"}`)
	c.want(`{"id":2,"ok":false}`)
}
