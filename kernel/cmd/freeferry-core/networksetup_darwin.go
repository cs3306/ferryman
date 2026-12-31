package main

import (
	"cmp"
	"context"
	"net"
	"os"
	"os/exec"
	"slices"
	"strconv"
	"strings"
	"time"
)

type command func(context.Context, ...string) (string, error)

func networksetup(ctx context.Context, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, "/usr/sbin/networksetup", args...)
	cmd.Env = append(os.Environ(), "LANG=C", "LC_ALL=C")
	b, err := cmd.Output()
	if err != nil || strings.HasPrefix(string(b), "** Error") {
		return "", errProxy
	}
	return string(b), nil
}

func (cmd command) services(ctx context.Context) (map[string]bool, error) {
	out, err := cmd(ctx, "-listallnetworkservices")
	if err != nil {
		return nil, err
	}
	header, rest, _ := strings.Cut(out, "\n")
	if !strings.HasPrefix(header, "An asterisk") {
		return nil, errProxy
	}
	services := map[string]bool{}
	for line := range strings.SplitSeq(rest, "\n") {
		if line == "" {
			continue
		}
		name, disabled := strings.CutPrefix(line, "*")
		services[name] = !disabled
	}
	return services, nil
}

// 每个服务两行：「(1) 名字」和「(Hardware Port: …, Device: en0)」。
func serviceOf(order, device string) string {
	var name string
	for line := range strings.SplitSeq(order, "\n") {
		if strings.HasPrefix(line, "(Hardware Port: ") {
			if strings.HasSuffix(line, ", Device: "+device+")") {
				return name
			}
		} else if _, rest, ok := strings.Cut(line, ") "); ok {
			name = rest
		}
	}
	return ""
}

func (cmd command) primary(ctx context.Context) string {
	r, err := currentRoutes()
	if err != nil {
		return ""
	}
	iface, err := net.InterfaceByIndex(cmp.Or(r[0].index, r[1].index))
	if err != nil {
		return ""
	}
	order, err := cmd(ctx, "-listnetworkserviceorder")
	if err != nil {
		return ""
	}
	return serviceOf(order, iface.Name)
}

var kinds = [...]string{"webproxy", "securewebproxy", "socksfirewallproxy"}

type endpoint struct {
	Enabled bool
	Server  string
	Port    int
}
type settings struct {
	Manual        [3]endpoint
	Authenticated bool
	PAC           bool
	URL           string
	Bypass        []string
}

func (s settings) equal(other settings) bool {
	return s.Manual == other.Manual && s.Authenticated == other.Authenticated &&
		s.PAC == other.PAC && s.URL == other.URL && slices.Equal(s.Bypass, other.Bypass)
}

func (s settings) local(port int) settings {
	for i := range s.Manual {
		s.Manual[i] = endpoint{true, "127.0.0.1", port}
	}
	s.PAC = false
	s.Bypass = slices.Clone(s.Bypass)
	for _, item := range []string{
		"localhost", "127.0.0.1", "::1", "127.0.0.0/8", "*.local", "<local>",
		"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "fc00::/7", "fe80::/10",
	} {
		if !slices.Contains(s.Bypass, item) {
			s.Bypass = append(s.Bypass, item)
		}
	}
	return s
}

func properties(out string) map[string]string {
	m := map[string]string{}
	for line := range strings.SplitSeq(out, "\n") {
		if k, v, ok := strings.Cut(line, ":"); ok {
			m[k] = strings.TrimSpace(v)
		}
	}
	return m
}

func (cmd command) read(ctx context.Context, name string) (settings, error) {
	var s settings
	for i, kind := range kinds {
		out, err := cmd(ctx, "-get"+kind, name)
		if err != nil {
			return s, err
		}
		m := properties(out)
		port, err := strconv.Atoi(m["Port"])
		server, ok := m["Server"]
		if err != nil || port < 0 || port > 65535 || !ok || m["Enabled"] != "Yes" && m["Enabled"] != "No" {
			return s, errProxy
		}
		if a := m["Authenticated Proxy Enabled"]; a != "" && a != "0" && a != "No" {
			s.Authenticated = true
		}
		s.Manual[i] = endpoint{m["Enabled"] == "Yes", server, port}
	}
	out, err := cmd(ctx, "-getautoproxyurl", name)
	if err != nil {
		return s, err
	}
	m := properties(out)
	url, ok := m["URL"]
	if !ok || m["Enabled"] != "Yes" && m["Enabled"] != "No" {
		return s, errProxy
	}
	s.PAC, s.URL = m["Enabled"] == "Yes", url
	out, err = cmd(ctx, "-getproxybypassdomains", name)
	if err != nil {
		return s, err
	}
	out = strings.TrimSuffix(out, "\n")
	if out != "" && !strings.HasPrefix(out, "There aren't any bypass domains set") {
		s.Bypass = strings.Split(out, "\n")
	}
	return s, nil
}

func state(on bool) string {
	if on {
		return "on"
	}
	return "off"
}

// networksetup 读不出认证凭据，覆盖后无法还原。
func (s settings) canReplace() bool { return !s.Authenticated }

func (cmd command) change(ctx context.Context, name string, current *settings, want settings, commit proxyStep[settings]) error {
	step := func(next settings, op string, args ...string) error {
		return commit(next, func() error {
			_, err := cmd(ctx, append([]string{"-set" + op, name}, args...)...)
			return err
		})
	}
	for i, kind := range kinds {
		target := want.Manual[i]
		cur := current.Manual[i]
		if cur.Server != target.Server || cur.Port != target.Port {
			next := *current
			next.Manual[i] = endpoint{true, target.Server, target.Port}
			if err := step(next, kind, target.Server, strconv.Itoa(target.Port), "off"); err != nil {
				if target.Enabled || target.Server != "" || target.Port != 0 {
					return err
				}
				// 部分系统不接受空地址，至少关掉代理，不能留着指向已退出的会话。
				next = *current
				next.Manual[i].Enabled = false
				if err := step(next, kind+"state", "off"); err != nil {
					return err
				}
			}
		}
		// -set…proxy 会自动启用，原先关闭的也要还原开关。
		if current.Manual[i].Enabled != target.Enabled {
			next := *current
			next.Manual[i] = target
			if err := step(next, kind+"state", state(target.Enabled)); err != nil {
				return err
			}
		}
	}
	if current.PAC != want.PAC {
		next := *current
		next.PAC = want.PAC
		if err := step(next, "autoproxystate", state(want.PAC)); err != nil {
			return err
		}
	}
	if !slices.Equal(current.Bypass, want.Bypass) {
		args := want.Bypass
		if len(args) == 0 {
			args = []string{"Empty"}
		}
		next := *current
		next.Bypass = want.Bypass
		if err := step(next, "proxybypassdomains", args...); err != nil {
			return err
		}
	}
	return nil
}
