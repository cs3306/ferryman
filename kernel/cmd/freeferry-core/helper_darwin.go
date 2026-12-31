package main

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"
	"time"

	"freeferry/kernel/internal/helper"
	"freeferry/kernel/internal/uplink"
	"golang.org/x/sys/unix"
)

type macHelper struct {
	root, path string
	dial       func(context.Context, string, string) (net.Conn, error)
	prompt     func(context.Context, ...string) ([]byte, error)
}

func localHelper() macHelper {
	var path string
	if exe, err := os.Executable(); err == nil {
		path = filepath.Join(filepath.Dir(exe), "freeferry-helper")
	}
	return macHelper{"/", path, (&net.Dialer{}).DialContext, func(ctx context.Context, args ...string) ([]byte, error) {
		cmd := exec.CommandContext(ctx, "/usr/bin/osascript", args...)
		cmd.Env = []string{"PATH=/usr/bin:/bin:/usr/sbin:/sbin", "LC_ALL=C"}
		return cmd.Output()
	}}
}

func (h macHelper) installed() bool {
	return h.matches(0, 0)
}

func (h macHelper) matches(uid, gid int) bool {
	check := func(p string, mode os.FileMode, size int64) bool {
		st, err := os.Lstat(p)
		if err != nil || st.Mode() != mode || st.Size() != size {
			return false
		}
		s := st.Sys().(*syscall.Stat_t)
		return int(s.Uid) == uid && int(s.Gid) == gid
	}
	plist, prog := filepath.Join(h.root, helper.Plist), filepath.Join(h.root, helper.Program)
	config := helper.Config(os.Getuid())
	if !check(plist, 0644, int64(len(config))) {
		return false
	}
	b, err := os.ReadFile(plist)
	if err != nil || string(b) != config {
		return false
	}
	st, err := os.Lstat(h.path)
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm()&0111 == 0 || !check(prog, 0755, st.Size()) {
		return false
	}
	local, err := os.ReadFile(h.path)
	if err != nil || len(local) == 0 {
		return false
	}
	installed, err := os.ReadFile(prog)
	return err == nil && bytes.Equal(installed, local)
}

const adminScript = `on run argv
    set cmd to quoted form of (item 1 of argv) & " " & quoted form of (item 2 of argv)
    if count of argv is 4 then set cmd to cmd & " " & quoted form of (item 4 of argv)
    try
        do shell script cmd with prompt (item 3 of argv) with administrator privileges
    on error number -128
        return "canceled"
    end try
    return "ok"
end run`

func (h macHelper) manage(ctx context.Context, action string) error {
	errHelper := errors.New("helper")
	st, err := os.Lstat(h.path)
	if err != nil || !st.Mode().IsRegular() || st.Mode().Perm()&0111 == 0 {
		return errHelper
	}
	args := []string{"-e", adminScript, h.path, action}
	switch action {
	case "install":
		args = append(args, "FreeFerry 的增强模式要安装一个系统组件，用来接管这台电脑的网络。", strconv.Itoa(os.Getuid()))
	case "uninstall":
		args = append(args, "FreeFerry 要移除增强模式的系统组件。")
	default:
		return errHelper
	}
	out, err := h.prompt(ctx, args...)
	if err != nil {
		return errHelper
	}
	switch strings.TrimSpace(string(out)) {
	case "ok":
		return nil
	case "canceled":
		return errors.New("canceled")
	default:
		return errHelper
	}
}

func (h macHelper) open(ctx context.Context) (t tunnel, err error) {
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	conn, err := h.dial(ctx, "unix", helper.Socket)
	if err != nil {
		return t, err
	}
	c, ok := conn.(*net.UnixConn)
	if !ok {
		conn.Close()
		return t, unix.EINVAL
	}
	stop := context.AfterFunc(ctx, func() { c.Close() })
	defer stop()
	release := uplink.Hold()
	defer func() {
		if t.file == nil {
			c.Close()
			release()
		}
	}()
	if _, err = io.WriteString(c, helper.Open); err != nil {
		return t, err
	}
	f, err := receiveTun(c)
	if err != nil {
		return t, err
	}
	if !stop() {
		f.Close()
		return t, ctx.Err()
	}
	lost := make(chan struct{})
	go func() { c.Read(make([]byte, 1)); close(lost) }()
	return tunnel{f, lost, func() {
		// 让组件在网卡仍在时撤路由。断开异常也不能阻塞停机。
		c.CloseWrite()
		select {
		case <-lost:
		case <-time.After(time.Second):
		}
		c.Close()
		f.Close()
		release()
	}}, nil
}

func receiveTun(c *net.UnixConn) (*os.File, error) {
	var b [128]byte
	oob := make([]byte, unix.CmsgSpace(4*16))
	n, m, flags, _, err := c.ReadMsgUnix(b[:], oob)
	if err != nil {
		return nil, err
	}
	msgs, err := unix.ParseSocketControlMessage(oob[:m])
	if err != nil {
		return nil, err
	}
	var fds []int
	defer func() {
		for _, fd := range fds {
			unix.Close(fd)
		}
	}()
	for i := range msgs {
		rights, err := unix.ParseUnixRights(&msgs[i])
		if err != nil {
			return nil, err
		}
		fds = append(fds, rights...)
	}
	if flags&(unix.MSG_CTRUNC|unix.MSG_TRUNC) != 0 || len(fds) != 1 {
		return nil, unix.EINVAL
	}
	for n < len(b) && bytes.IndexByte(b[:n], '\n') < 0 {
		k, err := c.Read(b[n:])
		if err != nil {
			return nil, err
		}
		n += k
	}
	line := string(b[:n])
	name, ok := strings.CutPrefix(line, `{"ok":"`)
	if !ok {
		return nil, unix.EINVAL
	}
	name, ok = strings.CutSuffix(name, "\"}\n")
	if !ok || !helper.ValidName(name) {
		return nil, unix.EINVAL
	}
	f := os.NewFile(uintptr(fds[0]), "utun")
	fds = nil
	return f, nil
}
