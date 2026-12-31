package main

import (
	"bytes"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"

	"freeferry/kernel/internal/helper"
	"golang.org/x/sys/unix"
)

func temporaryInstaller(t *testing.T) installer {
	root := filepath.Join(t.TempDir(), "测试 空格 ' \" ;")
	check(t, os.Mkdir(root, 0700))
	return installer{root, os.Getuid(), os.Getgid(), func(...string) error {
		t.Fatal("unexpected launchctl")
		return nil
	}}
}

func TestInstallReplaceRemove(t *testing.T) {
	i := temporaryInstaller(t)
	var calls [][]string
	i.ctl = func(args ...string) error { calls = append(calls, args); return nil }
	prog, plist := filepath.Join(i.root, helper.Program), filepath.Join(i.root, helper.Plist)
	check(t, i.change([]string{"install", "501"}))
	path, err := os.Executable()
	check(t, err)
	src, err := os.ReadFile(path)
	check(t, err)
	for _, uid := range []int{501, 502} {
		b, err := os.ReadFile(prog)
		check(t, err)
		if !bytes.Equal(b, src) {
			t.Fatal("binary")
		}
		config, err := os.ReadFile(plist)
		check(t, err)
		if string(config) != helper.Config(uid) || !strings.Contains(string(config), "<integer>384</integer>") || strings.Contains(string(config), i.root) {
			t.Fatal("plist")
		}
		for name, mode := range map[string]uint16{prog: 0755, plist: 0644} {
			var st unix.Stat_t
			check(t, unix.Lstat(name, &st))
			if st.Mode != unix.S_IFREG|mode || int(st.Uid) != i.uid || int(st.Gid) != i.gid {
				t.Fatal(st)
			}
		}
		if uid == 501 {
			check(t, os.WriteFile(prog, []byte("old"), 0755))
			check(t, i.change([]string{"install", "502"}))
		}
	}
	// launchd 停掉服务后不收拾这个文件。
	sock := filepath.Join(i.root, helper.Socket)
	check(t, os.MkdirAll(filepath.Dir(sock), 0755))
	check(t, os.WriteFile(sock, nil, 0600))
	check(t, i.change([]string{"uninstall"}))
	check(t, i.change([]string{"uninstall"}))
	for _, path := range []string{prog, plist, sock} {
		files, err := os.ReadDir(filepath.Dir(path))
		check(t, err)
		if len(files) != 0 {
			t.Fatal(files)
		}
	}
	add, del := []string{"bootstrap", "system", plist}, []string{"bootout", "system/" + helper.Label}
	if !reflect.DeepEqual(calls, [][]string{add, del, add, del}) {
		t.Fatal(calls)
	}
}

func TestRejectUnsafeInstallation(t *testing.T) {
	for _, bad := range [][]string{{}, {"install"}, {"install", "-1"}, {"install", "+1"}, {"install", "0"}, {"install", "4294967295"}, {"install", "501;true"}, {"uninstall", "foo"}, {"shell"}} {
		if temporaryInstaller(t).change(bad) == nil {
			t.Fatal(bad)
		}
	}
	for _, part := range []string{"Library", filepath.Dir(helper.Program), filepath.Dir(helper.Plist), helper.Program, helper.Plist} {
		t.Run(part, func(t *testing.T) {
			i := temporaryInstaller(t)
			target := filepath.Join(i.root, part)
			check(t, os.MkdirAll(filepath.Dir(target), 0755))
			real := filepath.Join(i.root, "data")
			check(t, os.WriteFile(real, []byte("keep"), 0600))
			check(t, os.Symlink(real, target))
			for _, args := range [][]string{{"install", "501"}, {"uninstall"}} {
				if i.change(args) == nil {
					t.Fatal(args)
				}
			}
			if _, err := os.Readlink(target); err != nil {
				t.Fatal(err)
			}
			if b, _ := os.ReadFile(real); string(b) != "keep" {
				t.Fatal("modified")
			}
			check(t, os.Remove(target))
			dir := part != helper.Plist && part != helper.Program
			if dir {
				check(t, os.Mkdir(target, 0755))
			} else {
				check(t, os.WriteFile(target, nil, 0644))
			}
			i.uid++
			if i.check(target, dir) == nil || i.change([]string{"install", "501"}) == nil || i.change([]string{"uninstall"}) == nil {
				t.Fatal("owner")
			}
		})
	}
}

func TestInstallFailure(t *testing.T) {
	i := temporaryInstaller(t)
	i.ctl = func(...string) error { return unix.EIO }
	if !errors.Is(i.change([]string{"install", "501"}), unix.EIO) {
		t.Fatal("bootstrap error")
	}
	for _, path := range []string{helper.Program, helper.Plist} {
		names, err := os.ReadDir(filepath.Dir(filepath.Join(i.root, path)))
		check(t, err)
		if len(names) != 0 {
			t.Fatal("leftovers", names)
		}
	}
	i.ctl = func(...string) error { return nil }
	check(t, i.change([]string{"install", "501"}))
	i.ctl = func(...string) error { return unix.EPERM }
	for _, args := range [][]string{{"install", "502"}, {"uninstall"}} {
		if i.change(args) == nil {
			t.Fatal("bootout error")
		}
		b, err := os.ReadFile(filepath.Join(i.root, helper.Plist))
		check(t, err)
		if string(b) != helper.Config(501) {
			t.Fatal("modified")
		}
	}
}
