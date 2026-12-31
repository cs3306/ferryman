//go:build darwin || windows

package main

import (
	"context"
	"strconv"
	"strings"
	"unicode/utf8"
)

type winProxy = proxyManager[winSettings, winSystem]

type winSettings struct {
	Flags               uint32
	Server, Bypass, PAC string
}

func (s winSettings) equal(other winSettings) bool { return s == other }

func (s winSettings) canReplace() bool {
	for _, v := range []string{s.Server, s.Bypass, s.PAC} {
		if strings.ContainsRune(v, 0) || !utf8.ValidString(v) {
			return false
		}
	}
	return true
}

func (s winSettings) local(port int) winSettings {
	// PROXY_TYPE_DIRECT | PROXY_TYPE_PROXY，不带自动检测和 PAC。
	s.Flags, s.Server, s.PAC = 3, "127.0.0.1:"+strconv.Itoa(port), ""
	seen := make(map[string]bool)
	for item := range strings.SplitSeq(s.Bypass, ";") {
		seen[strings.ToLower(strings.TrimSpace(item))] = true
	}
	var missing []string
	add := func(item string) {
		if !seen[item] {
			missing = append(missing, item)
		}
	}
	add("localhost")
	add("127.*")
	add("10.*")
	for i := 16; i <= 31; i++ {
		add("172." + strconv.Itoa(i) + ".*")
	}
	add("192.168.*")
	add("169.254.*")
	add("*.local")
	add("<local>")
	if len(missing) != 0 {
		if s.Bypass != "" && !strings.HasSuffix(s.Bypass, ";") {
			s.Bypass += ";"
		}
		s.Bypass += strings.Join(missing, ";")
	}
	return s
}

type winSystem struct {
	entries func() ([]string, error)
	query   func(string) (winSettings, error)
	write   func(string, winSettings) error
}

// 空连接名表示局域网。拨号连接本身也可能叫 LAN。
func (w winSystem) services(ctx context.Context) (map[string]bool, error) {
	if ctx.Err() != nil {
		return nil, errProxy
	}
	names, err := w.entries()
	if err != nil {
		return nil, errProxy
	}
	all := map[string]bool{"LAN": true}
	for _, name := range names {
		if name == "" || strings.ContainsRune(name, 0) || !utf8.ValidString(name) {
			return nil, errProxy
		}
		all["RAS:"+name] = true
	}
	return all, nil
}

func connection(name string) string {
	if name == "LAN" {
		return ""
	}
	return strings.TrimPrefix(name, "RAS:")
}

func (w winSystem) read(ctx context.Context, name string) (winSettings, error) {
	if ctx.Err() != nil {
		return winSettings{}, errProxy
	}
	return w.query(connection(name))
}

func (w winSystem) change(ctx context.Context, name string, current *winSettings, want winSettings, commit proxyStep[winSettings]) error {
	if *current == want {
		return nil
	}
	if !want.canReplace() {
		return errProxy
	}
	return commit(want, func() error {
		if ctx.Err() != nil || w.write(connection(name), want) != nil {
			return errProxy
		}
		// 组策略可能允许写入，却不让设置生效。
		got, err := w.read(ctx, name)
		if err != nil {
			return errProxy
		}
		if got != want {
			// 部分字段被锁时，只认本次写入的值和旧值，不能认领第三方设置。
			if (got.Flags == want.Flags || got.Flags == current.Flags) &&
				(got.Server == want.Server || got.Server == current.Server) &&
				(got.Bypass == want.Bypass || got.Bypass == current.Bypass) &&
				(got.PAC == want.PAC || got.PAC == current.PAC) {
				*current = got
			}
			return errProxy
		}
		return nil
	})
}

func recoveryEntry(exe string, update func(string) error) func(bool) error {
	return func(enable bool) error {
		if !enable {
			return update("")
		}
		if exe == "" || strings.ContainsAny(exe, "\x00\"") {
			return errProxy
		}
		return update(`"` + exe + `" --restore`)
	}
}
