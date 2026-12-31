//go:build linux

package main

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

var errNoDesktop = errors.New("本机没有可用的 GNOME 系统代理设置（没有 gsettings 或没有桌面会话）")

// GNOME 的系统代理。设置之前把原来的值存到文件里，断开、退出和下次启动时还原。
type sysProxy struct{ dir string }

var gnomeKeys = [][2]string{
	{"org.gnome.system.proxy", "mode"},
	{"org.gnome.system.proxy", "ignore-hosts"},
	{"org.gnome.system.proxy.http", "host"}, {"org.gnome.system.proxy.http", "port"},
	{"org.gnome.system.proxy.https", "host"}, {"org.gnome.system.proxy.https", "port"},
	{"org.gnome.system.proxy.socks", "host"}, {"org.gnome.system.proxy.socks", "port"},
}

// 有 gsettings 命令，并且当前能连上桌面会话（没有图形会话时命令会失败）。
func (p *sysProxy) available() bool {
	_, err := gsettings("get", "org.gnome.system.proxy", "mode")
	return err == nil
}

func (p *sysProxy) file() string { return filepath.Join(p.dir, "sysproxy-before.json") }

func gsettings(args ...string) (string, error) {
	path, err := exec.LookPath("gsettings")
	if err != nil {
		return "", errNoDesktop
	}
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()
	out, err := exec.CommandContext(ctx, path, args...).Output()
	return strings.TrimSpace(string(out)), err
}

func (p *sysProxy) set(port int) error {
	if !p.available() {
		return errNoDesktop
	}
	if _, err := os.Stat(p.file()); err != nil {
		before := map[string]string{}
		for _, k := range gnomeKeys {
			v, err := gsettings("get", k[0], k[1])
			if err != nil {
				return err
			}
			before[k[0]+" "+k[1]] = v
		}
		b, _ := json.Marshal(before)
		if err := writeAtomic(p.file(), b); err != nil {
			return err
		}
	}
	host, num := "127.0.0.1", strconv.Itoa(port)
	steps := [][]string{
		{"org.gnome.system.proxy.http", "host", host}, {"org.gnome.system.proxy.http", "port", num},
		{"org.gnome.system.proxy.https", "host", host}, {"org.gnome.system.proxy.https", "port", num},
		{"org.gnome.system.proxy.socks", "host", host}, {"org.gnome.system.proxy.socks", "port", num},
		{"org.gnome.system.proxy", "ignore-hosts", "['localhost', '127.0.0.0/8', '::1', '10.0.0.0/8', '172.16.0.0/12', '192.168.0.0/16']"},
		{"org.gnome.system.proxy", "mode", "manual"},
	}
	for _, s := range steps {
		if _, err := gsettings("set", s[0], s[1], s[2]); err != nil {
			p.restore()
			return err
		}
	}
	return nil
}

func (p *sysProxy) restore() {
	b, err := os.ReadFile(p.file())
	if err != nil {
		return
	}
	var before map[string]string
	if json.Unmarshal(b, &before) != nil {
		os.Remove(p.file())
		return
	}
	ok := true
	// 先放回模式以外的值，最后放回模式，避免中间出现指向错误端口的状态。
	for i := len(gnomeKeys) - 1; i >= 0; i-- {
		k := gnomeKeys[i]
		if v, has := before[k[0]+" "+k[1]]; has {
			if _, err := gsettings("set", k[0], k[1], v); err != nil {
				ok = false
			}
		}
	}
	if ok {
		os.Remove(p.file())
	}
}

// off 没设置；on 已设置；unsupported 这台机器没有 gsettings。
func (p *sysProxy) state() string {
	if !p.available() {
		return "unsupported"
	}
	if _, err := os.Stat(p.file()); err == nil {
		return "on"
	}
	return "off"
}
