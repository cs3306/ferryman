package main

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/netip"
	"os"
	"strings"
	"testing"
	"time"

	"freeferry/kernel/internal/helper"
	"golang.org/x/sys/unix"
)

func check(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func TestCredentials(t *testing.T) {
	t.Chdir(t.TempDir())
	l, err := net.Listen("unix", "test.sock")
	check(t, err)
	defer l.Close()
	check(t, os.Chmod("test.sock", 0600))
	c, err := net.Dial("unix", "test.sock")
	check(t, err)
	defer c.Close()
	peer, err := l.Accept()
	check(t, err)
	defer peer.Close()
	f, err := peer.(*net.UnixConn).File()
	check(t, err)
	defer f.Close()
	var st unix.Stat_t
	check(t, unix.Lstat("test.sock", &st))
	fd := int(f.Fd())
	if !authorized(fd, st) || authorized(-1, st) {
		t.Fatal("peer")
	}
	st.Uid++
	if authorized(fd, st) {
		t.Fatal("uid")
	}
	st.Uid--
	for _, mode := range []uint16{unix.S_IFLNK | 0600, unix.S_IFREG | 0600, unix.S_IFSOCK | 0666} {
		st.Mode = mode
		if authorized(fd, st) {
			t.Fatal("mode")
		}
	}
}

func pair(t *testing.T) (*net.UnixConn, *net.UnixConn) {
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM, 0)
	check(t, err)
	end := func(fd int) *net.UnixConn {
		f := os.NewFile(uintptr(fd), "test")
		c, err := net.FileConn(f)
		f.Close()
		check(t, err)
		check(t, c.SetDeadline(time.Now().Add(4*time.Second)))
		t.Cleanup(func() { c.Close() })
		return c.(*net.UnixConn)
	}
	return end(fds[0]), end(fds[1])
}

func lockFile(t *testing.T) *os.File {
	f, err := os.CreateTemp(t.TempDir(), "lock")
	check(t, err)
	t.Cleanup(func() { f.Close() })
	return f
}

func TestRequests(t *testing.T) {
	lock := lockFile(t)
	for _, test := range []struct{ request, want string }{
		{"bad", ""}, {`{"do":"quit"}`, ""}, {strings.Repeat("a", 300), ""},
		{`{"do":"open","version":2}`, `{"error":"version"}` + "\n"},
		{`{"do":"open","version":1,"path":"/bin/sh"}`, ""},
		{`{"do":"open","version":2,"version":1}`, ""},
	} {
		p, c := pair(t)
		_, err := io.WriteString(p, test.request+"\n")
		check(t, err)
		serve(t.Context(), c, lock, network{open: func() (*os.File, string, error) { t.Error("unexpected open"); return nil, "", unix.EIO }})
		c.Close()
		got, _ := io.ReadAll(p)
		if string(got) != test.want {
			t.Errorf("%s: %q", test.request, got)
		}
	}
	second, err := os.Open(lock.Name())
	check(t, err)
	defer second.Close()
	check(t, unix.Flock(int(lock.Fd()), unix.LOCK_EX))
	p, c := pair(t)
	serve(t.Context(), c, second, network{})
	c.Close()
	b, err := io.ReadAll(p)
	check(t, err)
	if string(b) != "{\"error\":\"busy\"}\n" {
		t.Fatal(string(b))
	}
}

type fakeNetwork struct {
	t      *testing.T
	file   *os.File
	fail   string
	routes []netip.Prefix
	dns    bool
	flush  int
}

func (f *fakeNetwork) step(name string) error {
	if f.fail == name {
		return unix.EIO
	}
	if f.fail == "panic:"+name {
		panic("test")
	}
	return nil
}

func (f *fakeNetwork) ops() network {
	return network{
		open: func() (*os.File, string, error) {
			if err := f.step("open"); err != nil {
				return nil, "", err
			}
			return f.file, "utun7", nil
		},
		configure: func(_ context.Context, name string) (int, error) {
			if name != "utun7" {
				f.t.Error(name)
			}
			return 7, f.step("configure")
		},
		route: func(index int, p netip.Prefix, add bool) error {
			if index != 7 {
				f.t.Error(index)
			}
			if add {
				if err := f.step(p.String()); err != nil {
					return err
				}
				f.routes = append(f.routes, p)
			} else {
				last := len(f.routes) - 1
				if last < 0 || f.routes[last] != p {
					f.t.Error("wrong rollback", p)
					return unix.EIO
				}
				f.routes = f.routes[:last]
			}
			return nil
		},
		dns: func(context.Context, context.CancelFunc) (func(), error) {
			f.dns = true
			return func() { f.dns = false }, f.step("dns")
		},
		flush: func(context.Context) error {
			f.flush++
			if f.flush == 1 && f.fail != "dns" {
				return f.step("flush")
			}
			if f.dns {
				f.t.Error("DNS still active")
			}
			return nil
		},
	}
}

func (f *fakeNetwork) clean(want int) {
	f.t.Helper()
	if f.dns || len(f.routes) > 0 || f.flush != want {
		f.t.Fatalf("leftovers %v", f)
	}
	if f.fail != "open" {
		if _, err := f.file.Stat(); err == nil {
			f.t.Fatal("open descriptor")
		}
	}
}

func TestRollback(t *testing.T) {
	lock := lockFile(t)
	steps := []string{"open", "configure", "dns", "flush", "panic:flush", "send"}
	for _, p := range publicRoutes() {
		steps = append(steps, p.String())
	}
	for _, step := range steps {
		t.Run(step, func(t *testing.T) {
			p, c := pair(t)
			file, err := os.Open(os.DevNull)
			check(t, err)
			defer file.Close()
			f := fakeNetwork{t: t, file: file, fail: step}
			_, err = io.WriteString(p, helper.Open)
			check(t, err)
			if step == "send" {
				check(t, c.CloseWrite())
			}
			if serve(t.Context(), c, lock, f.ops()) == nil {
				t.Fatal("expected failure")
			}
			c.Close()
			b, err := io.ReadAll(p)
			check(t, err)
			if step != "send" && string(b) != "{\"error\":\"tun\"}\n" {
				t.Fatal(string(b))
			}
			want := 0
			switch step {
			case "dns":
				want = 1
			case "flush", "panic:flush", "send":
				want = 2
			}
			f.clean(want)
		})
	}
}

func TestDescriptorAndDisconnect(t *testing.T) {
	for _, signal := range []bool{false, true} {
		t.Run(fmt.Sprint(signal), func(t *testing.T) {
			p, c := pair(t)
			lock := lockFile(t)
			r, w, err := os.Pipe()
			check(t, err)
			defer r.Close()
			defer w.Close()
			f := fakeNetwork{t: t, file: r}
			ctx, cancel := context.WithCancel(t.Context())
			defer cancel()
			done := make(chan error, 1)
			go func() { done <- serve(ctx, c, lock, f.ops()); c.Close() }()
			_, err = io.WriteString(p, helper.Open)
			check(t, err)
			line, oob := make([]byte, 128), make([]byte, unix.CmsgSpace(4))
			n, m, _, _, err := p.ReadMsgUnix(line, oob)
			check(t, err)
			if string(line[:n]) != "{\"ok\":\"utun7\"}\n" {
				t.Fatal(string(line[:n]))
			}
			msgs, err := unix.ParseSocketControlMessage(oob[:m])
			check(t, err)
			if len(msgs) != 1 {
				t.Fatal(msgs)
			}
			rights, err := unix.ParseUnixRights(&msgs[0])
			check(t, err)
			if len(rights) != 1 {
				t.Fatal(rights)
			}
			fd := os.NewFile(uintptr(rights[0]), "received")
			defer fd.Close()
			_, err = w.Write([]byte("x"))
			check(t, err)
			if _, err = io.ReadFull(fd, line[:1]); err != nil || line[0] != 'x' {
				t.Fatal("descriptor", err)
			}
			if signal {
				cancel()
			} else {
				p.Close()
			}
			select {
			case err = <-done:
				check(t, err)
			case <-time.After(3 * time.Second):
				t.Fatal("cleanup timeout")
			}
			f.clean(2)
		})
	}
}

func TestPublicRoutes(t *testing.T) {
	all := publicRoutes()
	for i, p := range all {
		if p.Addr().IsUnspecified() {
			t.Fatal(p)
		}
		for _, other := range all[:i] {
			if p.Overlaps(other) {
				t.Fatal(p, other)
			}
		}
	}
	for input, want := range map[string]bool{
		"1.1.1.1": true, "203.0.113.55": true, "172.32.0.0": true, "255.255.255.254": true, "1.0.0.0": true, "64:ff9b::1": true,
		"10.0.0.0": false, "127.0.0.1": false, "169.254.1.1": false, "172.31.255.255": false,
		"192.168.0.1": false, "224.0.0.0": false, "255.255.255.255": false,
		"2606:4700:4700::1111": true, "fc00::": false, "fdff::1": false, "fe80::": false, "ff02::1": false,
	} {
		got := false
		for _, p := range all {
			if p.Contains(netip.MustParseAddr(input)) {
				got = true
			}
		}
		if got != want {
			t.Error(input)
		}
	}
}
