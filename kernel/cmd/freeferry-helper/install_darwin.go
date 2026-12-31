package main

import (
	"context"
	"errors"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"syscall"

	"freeferry/kernel/internal/helper"
	"golang.org/x/sys/unix"
)

type installer struct {
	root     string
	uid, gid int
	ctl      func(...string) error
}

func launchctl(args ...string) error {
	err := execute(context.Background(), "/bin/launchctl", args...)
	var exit *exec.ExitError
	if args[0] == "bootout" && errors.As(err, &exit) && (exit.ExitCode() == int(unix.ESRCH) || exit.ExitCode() == 113) {
		return nil
	}
	return err
}

func (i installer) check(path string, dir bool) error {
	st, err := os.Lstat(path)
	if err != nil {
		return err
	}
	if int(st.Sys().(*syscall.Stat_t).Uid) != i.uid || st.Mode().Perm()&0022 != 0 {
		return unix.EPERM
	}
	if st.IsDir() != dir || !dir && !st.Mode().IsRegular() {
		return unix.EPERM
	}
	return nil
}

func (i installer) stage(dst string, src io.Reader, mode os.FileMode) (string, error) {
	f, err := os.CreateTemp(filepath.Dir(dst), ".freeferry-*")
	if err != nil {
		return "", err
	}
	defer f.Close()
	if _, err = io.Copy(f, src); err == nil {
		err = f.Chown(i.uid, i.gid)
	}
	if err == nil {
		err = f.Chmod(mode)
	}
	if err == nil {
		err = f.Sync()
	}
	if err == nil {
		err = f.Close()
	}
	if err != nil {
		os.Remove(f.Name())
		return "", err
	}
	return f.Name(), nil
}

func (i installer) change(args []string) error {
	remove := len(args) == 1 && args[0] == "uninstall"
	var uid uint64
	if !remove {
		if len(args) != 2 || args[0] != "install" {
			return unix.EINVAL
		}
		var err error
		uid, err = strconv.ParseUint(args[1], 10, 31)
		if err != nil || uid == 0 || strconv.FormatUint(uid, 10) != args[1] {
			return unix.EINVAL
		}
	}
	prog, plist := filepath.Join(i.root, helper.Program), filepath.Join(i.root, helper.Plist)
	for _, dir := range []string{i.root, filepath.Join(i.root, "Library"), filepath.Dir(prog), filepath.Dir(plist)} {
		err := i.check(dir, true)
		if os.IsNotExist(err) && !remove && dir != i.root {
			if err = os.Mkdir(dir, 0755); err == nil {
				err = i.check(dir, true)
			}
		}
		if err != nil && !(remove && os.IsNotExist(err)) {
			return err
		}
	}
	for _, path := range []string{prog, plist} {
		if err := i.check(path, false); err != nil && !os.IsNotExist(err) {
			return err
		}
	}
	var bin, config string
	if !remove {
		path, err := os.Executable()
		if err != nil {
			return err
		}
		src, err := os.OpenFile(path, os.O_RDONLY|unix.O_NOFOLLOW|unix.O_NONBLOCK, 0)
		if err != nil {
			return err
		}
		defer src.Close()
		if st, err := src.Stat(); err != nil || !st.Mode().IsRegular() {
			return unix.EINVAL
		}
		bin, err = i.stage(prog, src, 0755)
		if err != nil {
			return err
		}
		defer os.Remove(bin)
		config, err = i.stage(plist, strings.NewReader(helper.Config(int(uid))), 0644)
		if err != nil {
			return err
		}
		defer os.Remove(config)
	}
	if _, err := os.Lstat(plist); err == nil {
		if err = i.ctl("bootout", "system/"+helper.Label); err != nil {
			return err
		}
	} else if !os.IsNotExist(err) {
		return err
	}
	if remove {
		return errors.Join(unlink(plist), unlink(prog), unlink(filepath.Join(i.root, helper.Socket)))
	}
	if err := os.Rename(bin, prog); err != nil {
		return err
	}
	err := os.Rename(config, plist)
	if err == nil {
		err = i.ctl("bootstrap", "system", plist)
	}
	if err != nil {
		unlink(plist)
		unlink(prog)
	}
	return err
}

func unlink(path string) error {
	err := os.Remove(path)
	if os.IsNotExist(err) {
		return nil
	}
	return err
}
