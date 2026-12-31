//go:build darwin || windows

package main

import (
	"maps"
	"os"
	"slices"
	"strings"
	"testing"
)

const (
	vpnName = `公司 "研发" VPN`
	fakeExe = `C:\程序 文件\FreeFerry\freeferry-core.exe`
)

type fakeWindows struct {
	values         map[string]winSettings
	runOnce        string
	policy         string
	failAfterWrite bool
	writes         int
}

func fakeConnections() *fakeWindows {
	return &fakeWindows{values: map[string]winSettings{
		"":      {Flags: 13, PAC: "https://example.test/pac", Bypass: "*.test;LocalHost;"},
		"LAN":   {Flags: 1},
		vpnName: {Flags: 3, Server: "http=office:80;https=office:443", Bypass: "<local>"},
	}}
}

func (f *fakeWindows) manager(t *testing.T, dir string) *winProxy {
	t.Helper()
	p := &winProxy{dir: dir}
	t.Cleanup(func() {
		if p.lock != nil {
			p.lock.Close()
		}
	})
	p.runOnce = recoveryEntry(fakeExe, func(value string) error {
		if value == "" {
			if _, err := os.Stat(p.path()); !os.IsNotExist(err) {
				t.Error("记录仍在就删除了 RunOnce")
			}
		}
		f.runOnce = value
		return nil
	})
	p.cmd = winSystem{
		entries: func() ([]string, error) {
			names := slices.Collect(maps.Keys(f.values))
			return slices.DeleteFunc(names, func(name string) bool { return name == "" }), nil
		},
		query: func(name string) (winSettings, error) {
			v, ok := f.values[name]
			if !ok {
				return v, errProxy
			}
			return v, nil
		},
		write: func(name string, s winSettings) error {
			f.writes++
			records, err := p.readSnapshot()
			key := "RAS:" + name
			if name == "" {
				key = "LAN"
			}
			r := records[key]
			if err != nil || r == nil || r.Next == nil || *r.Next != s || r.Current != f.values[name] || f.runOnce != `"`+fakeExe+`" --restore` {
				t.Error("改代理之前必须记下当前值和目标值，并已登记 RunOnce")
			}
			if f.policy == "" || f.policy != name {
				f.values[name] = s
			}
			if f.failAfterWrite {
				return errProxy
			}
			return nil
		},
	}
	return p
}

func (f *fakeWindows) cleared(t *testing.T, p *winProxy, before map[string]winSettings) {
	t.Helper()
	if _, err := os.Stat(p.path()); !os.IsNotExist(err) || f.runOnce != "" || !maps.Equal(f.values, before) {
		t.Fatal("未还原连接或未清除记录")
	}
}

func TestWinProxy(t *testing.T) {
	ctx := t.Context()
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	if p.Set(ctx, 7890) != nil {
		t.Fatal("无法设置代理")
	}
	for name, s := range f.values {
		if s.Server != "127.0.0.1:7890" || s.Flags != 3 || s.PAC != "" || !strings.HasPrefix(s.Bypass, before[name].Bypass) {
			t.Fatal("代理或自动设置错误")
		}
		items := strings.Split(strings.ToLower(s.Bypass), ";")
		want := strings.Fields("localhost 127.* 10.* 172.16.* 172.17.* 172.18.* 172.19.* 172.20.* 172.21.* 172.22.* 172.23.* 172.24.* 172.25.* 172.26.* 172.27.* 172.28.* 172.29.* 172.30.* 172.31.* 192.168.* 169.254.* *.local <local>")
		for _, item := range want {
			if !slices.Contains(items, item) {
				t.Fatal("缺少例外")
			}
		}
		if len(items) != len(want)+strings.Count(s.Bypass, "*.test") {
			t.Fatal("重复追加例外")
		}
	}
	if p.Set(ctx, 7891) != nil || f.values[vpnName].Server != "127.0.0.1:7891" {
		t.Fatal("换端口")
	}
	edited := f.values[vpnName]
	edited.Bypass += ";my.site"
	f.values[vpnName], before[vpnName] = edited, edited
	p.Refresh(ctx)
	if p.Set(ctx, 0) != nil {
		t.Fatal("关闭代理")
	}
	f.cleared(t, p, before)
}

func TestWinRecoveryAndLock(t *testing.T) {
	ctx := t.Context()
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	if p.Set(ctx, 7900) != nil {
		t.Fatal("设置代理")
	}
	other := f.manager(t, p.dir)
	if other.Set(ctx, 0) == nil || f.runOnce == "" || f.writes != 3 {
		t.Fatal("抢了正在使用的锁")
	}
	f.failAfterWrite = true
	if p.apply(ctx, "LAN", 7901) == nil || p.lock.Close() != nil {
		t.Fatal("模拟写入后中断失败")
	}
	f.failAfterWrite = false
	f.runOnce = ""
	f.policy = vpnName
	if other.Set(ctx, 0) == nil || f.runOnce == "" || len(other.records) != 1 || other.lock.Close() != nil {
		t.Fatal("还原失败应保留记录和 RunOnce")
	}
	f.policy = ""
	next := f.manager(t, p.dir)
	c := connect(t, next)
	f.cleared(t, next, before)
	c.close()
}

func TestWinPolicyAndHotplug(t *testing.T) {
	ctx := t.Context()
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	f.policy = vpnName
	c := connect(t, p)
	c.send(`{"id":1,"do":"system","on":true,"port":7900}`)
	c.want(`{"error":"system-proxy","id":1}`)
	c.close()
	f.cleared(t, p, before)

	delete(f.values, vpnName)
	if p.Set(ctx, 7900) != nil {
		t.Fatal("设置代理")
	}
	f.values[vpnName] = before[vpnName]
	p.Refresh(ctx)
	if f.values[vpnName] != before[vpnName] || f.values[""] != before[""].local(7900) || len(p.records) != 2 {
		t.Fatal("新连接失败影响了已有连接")
	}
	f.policy = ""
	p.Refresh(ctx)
	if f.values[vpnName] != before[vpnName].local(7900) {
		t.Fatal("重试新连接")
	}
	delete(f.values, vpnName)
	p.Refresh(ctx)
	before[vpnName] = winSettings{Flags: 9}
	f.values[vpnName] = before[vpnName]
	p.Refresh(ctx)
	if f.values[vpnName] != before[vpnName].local(7900) || p.Set(ctx, 0) != nil {
		t.Fatal("同名连接重新出现")
	}
	f.cleared(t, p, before)
}

func TestWinRunOnceFailure(t *testing.T) {
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	p.runOnce = func(enable bool) error {
		if enable {
			return errProxy
		}
		return nil
	}
	if p.Set(t.Context(), 7890) == nil || f.writes != 0 {
		t.Fatal("无法登记 RunOnce 时不能接管")
	}
	f.cleared(t, p, before)
}

func TestWinRefuseInvalidEntry(t *testing.T) {
	f := fakeConnections()
	p := f.manager(t, t.TempDir())
	f.values["坏\x00名"] = winSettings{}
	if p.Set(t.Context(), 7890) == nil || f.writes != 0 {
		t.Fatal("非法连接名")
	}
}

func TestWinPartialPolicy(t *testing.T) {
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	write := p.cmd.write
	p.cmd.write = func(name string, s winSettings) error {
		if err := write(name, s); err != nil {
			return err
		}
		if name == vpnName {
			s.Bypass = before[name].Bypass
			f.values[name] = s
		}
		return nil
	}
	if p.Set(t.Context(), 7890) == nil {
		t.Fatal("漏报部分设置被策略锁定")
	}
	f.cleared(t, p, before)
}

func TestWinDeleteRetry(t *testing.T) {
	ctx := t.Context()
	f := fakeConnections()
	before := maps.Clone(f.values)
	p := f.manager(t, t.TempDir())
	if p.Set(ctx, 7890) != nil {
		t.Fatal("设置代理")
	}
	update := p.runOnce
	p.runOnce = func(bool) error { return errProxy }
	if p.Set(ctx, 0) == nil || f.runOnce == "" {
		t.Fatal("未报告 RunOnce 清除失败")
	}
	p.runOnce = update
	if p.Set(ctx, 0) != nil {
		t.Fatal("重试清除 RunOnce")
	}
	f.cleared(t, p, before)
}
