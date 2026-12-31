//go:build darwin || windows

package main

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"maps"
	"os"
	"path/filepath"
	"slices"
)

var errProxy = errors.New("system-proxy")

type proxySettings[S any] interface {
	equal(S) bool
	local(int) S
	canReplace() bool
}

type proxyStep[S any] func(S, func() error) error

type proxySystem[S any] interface {
	services(context.Context) (map[string]bool, error)
	read(context.Context, string) (S, error)
	change(context.Context, string, *S, S, proxyStep[S]) error
}

type record[S proxySettings[S]] struct {
	Before, Current S
	Next            *S `json:",omitempty"`
	absent          bool
}

type proxyManager[S proxySettings[S], C proxySystem[S]] struct {
	dir     string
	cmd     C
	primary func(context.Context) string // 正在用的服务，认不出返回空
	lock    *os.File
	records map[string]*record[S]
	port    int
	runOnce func(bool) error
	armed   bool
}

func (p *proxyManager[S, C]) path() string { return filepath.Join(p.dir, "proxy-before.json") }

func (p *proxyManager[S, C]) readSnapshot() (map[string]*record[S], error) {
	saved := make(map[string]*record[S])
	f, err := openSnapshot(p.path())
	if errors.Is(err, os.ErrNotExist) {
		return saved, nil
	}
	if err != nil {
		return nil, err
	}
	defer f.Close()
	if info, err := f.Stat(); err != nil || !info.Mode().IsRegular() {
		return nil, errProxy
	}
	data, err := io.ReadAll(io.LimitReader(f, maxLine+1))
	if err != nil || len(data) > maxLine || json.Unmarshal(data, &saved) != nil || saved == nil {
		return nil, errProxy
	}
	for name, r := range saved {
		if name == "" || r == nil {
			return nil, errProxy
		}
	}
	return saved, nil
}

func (p *proxyManager[S, C]) load() error {
	if p.lock != nil {
		return nil
	}
	if p.dir == "" || os.MkdirAll(p.dir, 0700) != nil {
		return errProxy
	}
	f, err := lockProxy(filepath.Join(p.dir, "proxy.lock"))
	if err != nil {
		return err
	}
	saved, err := p.readSnapshot()
	if err != nil {
		f.Close()
		return err
	}
	p.lock, p.records = f, saved
	if p.runOnce != nil {
		// RunOnce 在执行前会被系统删除。登记失败也要尽力还原。
		if len(saved) != 0 {
			p.armed = true
			_ = p.runOnce(true)
		} else {
			p.armed = p.runOnce(false) != nil
		}
	}
	return nil
}

func (p *proxyManager[S, C]) save() error {
	if len(p.records) == 0 {
		err := os.Remove(p.path())
		if err != nil && !errors.Is(err, os.ErrNotExist) {
			return err
		}
		if p.runOnce != nil && p.armed {
			if err := p.runOnce(false); err != nil {
				return err
			}
			p.armed = false
		}
		return nil
	}
	f, err := os.CreateTemp(p.dir, ".proxy-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	err = json.NewEncoder(f).Encode(p.records)
	if err == nil && p.runOnce != nil {
		// 不留下超过读取上限的记录。
		if n, e := f.Seek(0, io.SeekCurrent); e != nil || n > maxLine {
			err = errProxy
		}
	}
	if err == nil {
		err = f.Sync()
	}
	if e := f.Close(); err == nil {
		err = e
	}
	if err != nil {
		return err
	}
	if p.runOnce != nil && !p.armed {
		if err := p.runOnce(true); err != nil {
			return err
		}
		p.armed = true
	}
	return os.Rename(f.Name(), p.path())
}

func (r *record[S]) owns(current S) bool {
	return current.equal(r.Current) || r.Next != nil && current.equal(*r.Next)
}

func (p *proxyManager[S, C]) change(ctx context.Context, name string, want S) error {
	r := p.records[name]
	// 每一步先落盘。断电时命令可能已经生效，也可能还没执行。
	return p.cmd.change(ctx, name, &r.Current, want, func(next S, write func() error) error {
		r.Next = &next
		if err := p.save(); err != nil {
			return err
		}
		if err := write(); err != nil {
			return err
		}
		r.Current, r.Next = next, nil
		return nil
	})
}

func (p *proxyManager[S, C]) restoreService(ctx context.Context, name string) error {
	r := p.records[name]
	now, err := p.cmd.read(ctx, name)
	if err != nil {
		return err
	}
	if !r.owns(now) {
		return nil
	}
	r.Current, r.Next = now, nil
	return p.change(ctx, name, r.Before)
}

func (p *proxyManager[S, C]) restore(ctx context.Context) error {
	p.port = 0
	if len(p.records) == 0 {
		if p.armed {
			return p.save()
		}
		return nil
	}
	services, err := p.cmd.services(ctx)
	if err != nil {
		return err
	}
	var failed bool
	for name := range p.records {
		if _, exists := services[name]; exists && p.restoreService(ctx, name) != nil {
			failed = true
			continue
		}
		delete(p.records, name)
	}
	if p.save() != nil || failed {
		return errProxy
	}
	return nil
}

// 改一个服务要半秒，只动正在用的那个，换了网 Refresh 再跟上。认不出就全设。
func (p *proxyManager[S, C]) targets(ctx context.Context, services map[string]bool) []string {
	if p.primary != nil {
		if name := p.primary(ctx); services[name] {
			return []string{name}
		}
	}
	names := slices.Sorted(maps.Keys(services))
	return slices.DeleteFunc(names, func(name string) bool { return !services[name] })
}

func (p *proxyManager[S, C]) Set(ctx context.Context, port int) error {
	if err := p.load(); err != nil {
		return err
	}
	if port == 0 {
		return p.restore(ctx)
	}
	if p.port == 0 && (len(p.records) > 0 || p.armed) {
		if err := p.restore(ctx); err != nil {
			return err
		}
	}
	services, err := p.cmd.services(ctx)
	if err != nil {
		return err
	}
	for _, name := range p.targets(ctx, services) {
		if err := p.apply(ctx, name, port); err != nil {
			cleanup, cancel := context.WithTimeout(context.WithoutCancel(ctx), restoreLimit)
			defer cancel()
			_ = p.restore(cleanup)
			return err
		}
	}
	p.port = port
	return nil
}

func (p *proxyManager[S, C]) apply(ctx context.Context, name string, port int) error {
	now, err := p.cmd.read(ctx, name)
	if err != nil {
		return err
	}
	r := p.records[name]
	if !now.canReplace() {
		return errProxy
	}
	if r == nil || r.absent && !r.owns(now) {
		r = &record[S]{Before: now}
		p.records[name] = r
	} else if !r.owns(now) {
		return errProxy
	}
	r.Current, r.Next, r.absent = now, nil, false
	if err := p.change(ctx, name, r.Before.local(port)); err != nil {
		return err
	}
	return p.save()
}

func (p *proxyManager[S, C]) Refresh(ctx context.Context) {
	if p.port == 0 {
		return
	}
	services, err := p.cmd.services(ctx)
	if err != nil {
		return
	}
	for name, r := range p.records {
		if _, ok := services[name]; !ok {
			r.absent = true
		}
	}
	for _, name := range p.targets(ctx, services) {
		if r := p.records[name]; r != nil && !r.absent && r.Next == nil {
			continue
		}
		if p.apply(ctx, name, p.port) == nil || p.records[name] == nil {
			continue
		}
		// 热插拔失败只回滚新服务，其他服务保持可用。
		if p.restoreService(ctx, name) == nil {
			delete(p.records, name)
			_ = p.save()
		}
	}
}
