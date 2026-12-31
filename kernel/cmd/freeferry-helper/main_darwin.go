package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"io"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"os/signal"
	"time"

	"freeferry/kernel/internal/helper"
	"golang.org/x/sys/unix"
)

func main() {
	defer func() {
		if recover() != nil {
			os.Exit(1)
		}
	}()
	if os.Geteuid() != 0 || run(os.Args[1:]) != nil {
		os.Exit(1)
	}
}

func run(args []string) error {
	if len(args) != 0 {
		return (installer{"/", 0, 0, launchctl}).change(args)
	}
	ctx, stop := signal.NotifyContext(context.Background(), unix.SIGTERM)
	defer stop()
	c, err := net.FileConn(os.Stdin)
	if err != nil {
		return err
	}
	defer c.Close()
	u, ok := c.(*net.UnixConn)
	var sock unix.Stat_t
	if !ok || unix.Lstat(helper.Socket, &sock) != nil || !authorized(0, sock) {
		return unix.EPERM
	}
	lock, err := os.Open(helper.Plist)
	if err != nil {
		return err
	}
	defer lock.Close()
	return serve(ctx, u, lock, network{openTun, configure, changeRoute, startDNS, flush})
}

func authorized(fd int, st unix.Stat_t) bool {
	if st.Mode != unix.S_IFSOCK|0600 {
		return false
	}
	cred, err := unix.GetsockoptXucred(fd, unix.SOL_LOCAL, unix.LOCAL_PEERCRED)
	return err == nil && cred.Uid == st.Uid
}

func command(ctx context.Context, path string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, path, args...)
	cmd.Env = []string{"PATH=/usr/bin:/bin:/usr/sbin:/sbin", "LC_ALL=C"}
	cmd.Dir = "/"
	return cmd
}

func execute(ctx context.Context, path string, args ...string) error {
	ctx, cancel := context.WithTimeout(ctx, 4*time.Second)
	defer cancel()
	return command(ctx, path, args...).Run()
}

type network struct {
	open      func() (*os.File, string, error)
	configure func(context.Context, string) (int, error)
	route     func(int, netip.Prefix, bool) error
	dns       func(context.Context, context.CancelFunc) (func(), error)
	flush     func(context.Context) error
}

func serve(parent context.Context, c *net.UnixConn, lock *os.File, n network) error {
	ctx, cancel := context.WithCancel(parent)
	defer cancel()
	stop := context.AfterFunc(parent, func() { c.Close() })
	defer stop()
	c.SetReadDeadline(time.Now().Add(10 * time.Second))
	if err := unix.Flock(int(lock.Fd()), unix.LOCK_EX|unix.LOCK_NB); err != nil {
		if err == unix.EWOULDBLOCK {
			io.WriteString(c, "{\"error\":\"busy\"}\n")
		}
		return err
	}
	defer unix.Flock(int(lock.Fd()), unix.LOCK_UN)
	r := bufio.NewReaderSize(c, 256)
	line, err := r.ReadSlice('\n')
	if err != nil || r.Buffered() != 0 {
		return unix.EINVAL
	}
	var compact bytes.Buffer
	if json.Compact(&compact, line) != nil {
		return unix.EINVAL
	}
	compact.WriteByte('\n')
	switch compact.String() {
	case helper.Open, "{\"version\":1,\"do\":\"open\"}\n":
	default:
		var req struct {
			Do      string
			Version int
		}
		if json.Unmarshal(line, &req) != nil || req.Do != "open" || req.Version == 1 {
			return unix.EINVAL
		}
		_, err = io.WriteString(c, "{\"error\":\"version\"}\n")
		return err
	}
	c.SetReadDeadline(time.Time{})
	go func() { r.ReadByte(); cancel() }()
	if err := n.takeover(ctx, cancel, c); err != nil {
		io.WriteString(c, "{\"error\":\"tun\"}\n")
		return err
	}
	return nil
}

func (n network) takeover(ctx context.Context, cancel context.CancelFunc, c *net.UnixConn) (err error) {
	defer func() {
		if recover() != nil {
			err = unix.EIO
		}
	}()
	f, name, err := n.open()
	if err != nil {
		return err
	}
	defer f.Close()
	index, err := n.configure(ctx, name)
	if err != nil {
		return err
	}
	routes := publicRoutes()
	added := 0
	var stopDNS func()
	defer func() {
		for i := added - 1; i >= 0; i-- {
			n.route(index, routes[i], false)
		}
		if stopDNS != nil {
			stopDNS()
			n.flush(context.Background())
		}
	}()
	for _, prefix := range routes {
		if err = ctx.Err(); err != nil {
			return err
		}
		if err = n.route(index, prefix, true); err != nil {
			return err
		}
		added++
	}
	stopDNS, err = n.dns(ctx, cancel)
	if err != nil {
		return err
	}
	if err = n.flush(ctx); err != nil {
		return err
	}
	if err = ctx.Err(); err != nil {
		return err
	}
	line := []byte("{\"ok\":\"" + name + "\"}\n")
	rights := unix.UnixRights(int(f.Fd()))
	w, oob, err := c.WriteMsgUnix(line, rights, nil)
	f.Close()
	if err != nil {
		return err
	}
	if w != len(line) || oob != len(rights) {
		return io.ErrShortWrite
	}
	<-ctx.Done()
	return nil
}
