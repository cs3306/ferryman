package main

import (
	"context"
	"errors"
	"fmt"
	"os"
	"slices"
	"strconv"
	"strings"
	"testing"
)

const service = `家庭 "Wi-Fi" 与 USB '网卡'`

var original = settings{
	Manual: [3]endpoint{{true, "old.example", 3128}, {false, "secure.example", 8080}, {}},
	PAC:    true, URL: "https://example.test/code.pac",
	Bypass: []string{"*.example.test", "localhost"},
}

type fakeSetup struct {
	values   map[string]settings
	disabled map[string]bool
	fail     func([]string) bool
	writes   int
}

func yes(on bool) string {
	if on {
		return "Yes"
	}
	return "No"
}

func (f *fakeSetup) run(ctx context.Context, args ...string) (string, error) {
	if err := ctx.Err(); err != nil {
		return "", err
	}
	op := args[0]
	if op == "-listallnetworkservices" {
		out := "An asterisk (*) denotes that a network service is disabled.\n"
		for name := range f.values {
			if f.disabled[name] {
				out += "*"
			}
			out += name + "\n"
		}
		return out, nil
	}
	name := args[1]
	s, ok := f.values[name]
	if !ok || f.fail != nil && f.fail(args) {
		return "", errors.New("fake networksetup failure")
	}
	switch op {
	case "-getautoproxyurl":
		return fmt.Sprintf("URL: %s\nEnabled: %s\n", s.URL, yes(s.PAC)), nil
	case "-setautoproxystate":
		s.PAC = args[2] == "on"
	case "-getproxybypassdomains":
		if len(s.Bypass) == 0 {
			return "There aren't any bypass domains set on " + name + ".\n", nil
		}
		return strings.Join(s.Bypass, "\n") + "\n", nil
	case "-setproxybypassdomains":
		s.Bypass = args[2:]
		if args[2] == "Empty" {
			s.Bypass = nil
		}
	default:
		i := slices.Index([]string{"webproxy", "securewebproxy", "socksfirewallproxy"}, strings.TrimSuffix(op[4:], "state"))
		if i < 0 {
			return "", errors.New("bad command")
		}
		e := &s.Manual[i]
		if strings.HasPrefix(op, "-get") {
			return fmt.Sprintf("Enabled: %s\nServer: %s\nPort: %d\nAuthenticated Proxy Enabled: %s\n", yes(e.Enabled), e.Server, e.Port, yes(s.Authenticated)), nil
		}
		if strings.HasSuffix(op, "state") {
			e.Enabled = args[2] == "on"
		} else {
			port, err := strconv.Atoi(args[3])
			if err != nil || len(args) != 5 || args[4] != "off" {
				return "", errors.New("bad proxy")
			}
			*e = endpoint{true, args[2], port}
		}
	}
	f.writes++
	f.values[name] = s
	return "", nil
}

func testProxy(t *testing.T, f *fakeSetup, dir string) *macProxy {
	p := &macProxy{dir: dir, cmd: f.run}
	t.Cleanup(func() {
		if p.lock != nil {
			p.lock.Close()
		}
	})
	return p
}

func check(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func snapshotGone(t *testing.T, p *macProxy) {
	t.Helper()
	if _, err := os.Stat(p.path()); !os.IsNotExist(err) {
		t.Fatal("snapshot left behind")
	}
}

func TestProxyRoundTrip(t *testing.T) {
	ctx := t.Context()
	f := &fakeSetup{values: map[string]settings{service: original, "USB LAN": {}, "disabled": {}}, disabled: map[string]bool{"disabled": true}}
	p := testProxy(t, f, t.TempDir())
	check(t, p.Set(ctx, 8088))
	st, err := os.Stat(p.path())
	check(t, err)
	if st.Mode().Perm() != 0600 {
		t.Fatal("snapshot permissions")
	}
	for _, name := range []string{service, "USB LAN"} {
		s := f.values[name]
		for _, v := range s.Manual {
			if v != (endpoint{true, "127.0.0.1", 8088}) {
				t.Fatal("proxy")
			}
		}
		if s.PAC || !slices.Contains(s.Bypass, "*.local") || !slices.Contains(s.Bypass, "192.168.0.0/16") {
			t.Fatal("PAC/bypass")
		}
	}
	if !slices.Equal(f.values[service].Bypass[:2], original.Bypass) || !f.values["disabled"].equal(settings{}) {
		t.Fatal("changed bypass or disabled service")
	}
	check(t, p.Set(ctx, 8090))
	if f.values[service].Manual[1].Port != 8090 {
		t.Fatal("new port")
	}
	check(t, p.Set(ctx, 0))
	if !f.values[service].equal(original) || !f.values["USB LAN"].equal(settings{}) {
		t.Fatal("restore")
	}
	snapshotGone(t, p)
}

func TestProxyUserChange(t *testing.T) {
	for _, change := range []func(*settings){
		func(s *settings) { s.Manual[2].Port++ },
		func(s *settings) { s.Bypass = []string{"edited"} },
		func(s *settings) { s.PAC = true },
		func(s *settings) { s.URL = "new" },
		func(s *settings) { s.Authenticated = true },
	} {
		f := &fakeSetup{values: map[string]settings{service: original, "other": {}}}
		p := testProxy(t, f, t.TempDir())
		check(t, p.Set(t.Context(), 8888))
		edited := f.values[service]
		change(&edited)
		f.values[service] = edited
		p.Refresh(t.Context())
		check(t, p.Set(t.Context(), 0))
		if !f.values[service].equal(edited) || !f.values["other"].equal(settings{}) {
			t.Fatal("user change overwritten or other service ignored")
		}
		snapshotGone(t, p)
	}
}

func TestProxyLockAndRecovery(t *testing.T) {
	ctx := t.Context()
	f := &fakeSetup{values: map[string]settings{service: original}}
	p := testProxy(t, f, t.TempDir())
	check(t, p.Set(ctx, 8888))
	next := testProxy(t, f, p.dir)
	if next.Set(ctx, 0) == nil {
		t.Fatal("took over active manager")
	}
	check(t, p.lock.Close())
	c := connect(t, next)
	if !f.values[service].equal(original) {
		t.Fatal("startup restore")
	}
	snapshotGone(t, next)
	c.close()
}

func TestProxyServices(t *testing.T) {
	ctx := t.Context()
	f := &fakeSetup{values: map[string]settings{service: original, "USB": {}}, disabled: map[string]bool{}}
	p := testProxy(t, f, t.TempDir())
	check(t, p.Set(ctx, 8888))
	delete(f.values, "USB")
	f.disabled[service] = true
	f.values["新网卡 1"] = settings{}
	p.Refresh(ctx)
	if !f.values["新网卡 1"].equal((settings{}).local(8888)) {
		t.Fatal("new service")
	}
	f.values["USB"] = original
	p.Refresh(ctx)
	if !f.values["USB"].equal(original.local(8888)) {
		t.Fatal("recreated service")
	}
	check(t, p.Set(ctx, 0))
	if !f.values[service].equal(original) || !f.values["新网卡 1"].equal(settings{}) || !f.values["USB"].equal(original) {
		t.Fatal("removed or disabled service")
	}
	snapshotGone(t, p)
}

func TestProxyEmptyServer(t *testing.T) {
	f := &fakeSetup{values: map[string]settings{service: {}}}
	p := testProxy(t, f, t.TempDir())
	check(t, p.Set(t.Context(), 8888))
	f.fail = func(a []string) bool { return len(a) >= 3 && a[2] == "" }
	check(t, p.Set(t.Context(), 0))
	for _, proxy := range f.values[service].Manual {
		if proxy.Enabled {
			t.Fatal("left a dead proxy enabled")
		}
	}
}

func TestProxyFailure(t *testing.T) {
	ctx := t.Context()
	f := &fakeSetup{values: map[string]settings{"A": original, "B": {}}}
	p := testProxy(t, f, t.TempDir())
	f.fail = func(a []string) bool { return a[1] == "B" && a[0] == "-setsecurewebproxy" }
	if p.Set(ctx, 8888) == nil || !f.values["A"].equal(original) || !f.values["B"].equal(settings{}) {
		t.Fatal("rollback")
	}
	snapshotGone(t, p)
	delete(f.values, "B")
	check(t, p.Set(ctx, 8888))
	f.values["B"] = settings{}
	p.Refresh(ctx)
	if !f.values["A"].equal(original.local(8888)) || !f.values["B"].equal(settings{}) {
		t.Fatal("hotplug rollback")
	}
	f.fail = nil
	p.Refresh(ctx)
	if !f.values["B"].equal((settings{}).local(8888)) {
		t.Fatal("retry")
	}
	f.fail = func(a []string) bool { return a[1] == "A" && a[0] == "-setautoproxystate" }
	if p.Set(ctx, 0) == nil {
		t.Fatal("restore failed silently")
	}
	check(t, p.lock.Close())
	f.fail = nil
	next := testProxy(t, f, p.dir)
	check(t, next.Set(ctx, 0))
	if !f.values["A"].equal(original) || !f.values["B"].equal(settings{}) {
		t.Fatal("resume restore")
	}
	snapshotGone(t, next)
}

func TestInterruptedCommand(t *testing.T) {
	f := &fakeSetup{values: map[string]settings{service: original}}
	p := testProxy(t, f, t.TempDir())
	p.cmd = func(ctx context.Context, a ...string) (string, error) {
		out, err := f.run(ctx, a...)
		if a[0] == "-setsecurewebproxy" {
			return "", errProxy
		}
		return out, err
	}
	check(t, p.load())
	if p.apply(t.Context(), service, 8888) == nil || f.writes != 2 {
		t.Fatal("expected interruption")
	}
	check(t, p.lock.Close())
	next := testProxy(t, f, p.dir)
	check(t, next.Set(t.Context(), 0))
	if !f.values[service].equal(original) {
		t.Fatal("partial write")
	}
	snapshotGone(t, next)
}

func TestUnreadableSnapshot(t *testing.T) {
	f := &fakeSetup{values: map[string]settings{service: original}}
	p := testProxy(t, f, t.TempDir())
	check(t, os.WriteFile(p.path(), []byte("{"), 0600))
	if p.Set(t.Context(), 8888) == nil || f.writes != 0 {
		t.Fatal("overwrote unrecognized snapshot")
	}
	b, err := os.ReadFile(p.path())
	check(t, err)
	if string(b) != "{" {
		t.Fatal("lost snapshot")
	}
}

func TestPrimaryFirst(t *testing.T) {
	order := "An asterisk (*) denotes that a network service is disabled.\n(1) Ethernet\n(Hardware Port: Ethernet, Device: en0)\n\n(*) 旧的 (备用)\n(Hardware Port: Wi-Fi, Device: en2)\n\n(2) 家里 Wi-Fi\n(Hardware Port: Wi-Fi, Device: en1)\n"
	for device, want := range map[string]string{"en0": "Ethernet", "en1": "家里 Wi-Fi", "en2": "旧的 (备用)", "utun3": "", "en": ""} {
		if got := serviceOf(order, device); got != want {
			t.Errorf("%s: %q", device, got)
		}
	}
}

func TestPrimaryFollowsNetwork(t *testing.T) {
	ctx := context.Background()
	f := &fakeSetup{values: map[string]settings{"Ethernet": original, service: original, "旧网卡": original}, disabled: map[string]bool{"旧网卡": true}}
	p := testProxy(t, f, t.TempDir())
	using := service
	p.primary = func(context.Context) string { return using }
	local := original.local(7899)
	check(t, p.Set(ctx, 7899))
	if !f.values[service].equal(local) || !f.values["Ethernet"].equal(original) {
		t.Fatal("应该只设正在用的服务")
	}
	using = "Ethernet"
	p.Refresh(ctx)
	if !f.values["Ethernet"].equal(local) {
		t.Fatal("换了网应该跟上")
	}
	check(t, p.Set(ctx, 0))
	using = "" // 认不出时全设，停用的不碰
	check(t, p.Set(ctx, 7899))
	if !f.values["Ethernet"].equal(local) || !f.values[service].equal(local) || !f.values["旧网卡"].equal(original) {
		t.Fatal("认不出正在用的服务时应该全设")
	}
	check(t, p.Set(ctx, 0))
	for name, s := range f.values {
		if !s.equal(original) {
			t.Errorf("%s 没还原", name)
		}
	}
}
