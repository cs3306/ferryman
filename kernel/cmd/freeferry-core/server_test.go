//go:build !android

package main

import (
	"bufio"
	"context"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"
)

type fakeProxy struct {
	ports []int
	set   func(context.Context, int) error
}

func (p *fakeProxy) Set(ctx context.Context, port int) error {
	p.ports = append(p.ports, port)
	if p.set != nil {
		return p.set(ctx, port)
	}
	return nil
}
func (*fakeProxy) Refresh(context.Context) {}

type client struct {
	t     *testing.T
	in    *io.PipeWriter
	lines chan string
	done  chan struct{}
}

func connect(t *testing.T, p systemProxy) *client { return connectHelper(t, p, nil) }

func connectHelper(t *testing.T, p systemProxy, h component) *client {
	t.Helper()
	in, w := io.Pipe()
	r, out := io.Pipe()
	c := &client{t, w, make(chan string, 16), make(chan struct{})}
	ctx, cancel := context.WithCancel(t.Context())
	go func() {
		defer close(c.done)
		defer in.Close()
		defer out.Close()
		serve(ctx, in, out, p, func(_ context.Context, emit func(message), _ chan<- struct{}) {
			emit(message{"event": "network", "up": true})
		}, h)
	}()
	go func() {
		defer close(c.lines)
		defer r.Close()
		s := bufio.NewScanner(r)
		for s.Scan() {
			select {
			case c.lines <- s.Text():
			case <-ctx.Done():
				return
			}
		}
	}()
	t.Cleanup(func() { cancel(); c.close() })
	c.want(`{"event":"network","up":true}`)
	return c
}

func await(t *testing.T, done <-chan struct{}) {
	t.Helper()
	select {
	case <-done:
	case <-time.After(7 * time.Second):
		t.Fatal("timeout")
	}
}
func (c *client) close() {
	c.in.Close()
	await(c.t, c.done)
}
func (c *client) send(line string) {
	c.t.Helper()
	if _, err := io.WriteString(c.in, line+"\n"); err != nil {
		c.t.Fatal(err)
	}
}
func (c *client) next() string {
	c.t.Helper()
	select {
	case line := <-c.lines:
		if !json.Valid([]byte(line)) {
			c.t.Fatal("invalid response or early EOF")
		}
		return line
	case <-time.After(5 * time.Second):
		c.t.Fatal("no reply")
	}
	return ""
}
func (c *client) want(line string) {
	c.t.Helper()
	if got := c.next(); got != line {
		c.t.Fatalf("got %q, want %q", got, line)
	}
}

func TestProtocol(t *testing.T) {
	c := connect(t, &fakeProxy{})
	c.send(`{"id":1,"do":"hello"}`)
	if !strings.HasPrefix(c.next(), `{"id":1,"ok":{"version":"Xray `) {
		t.Fatal("version")
	}
	c.send(`{"id":2,"do":"read","body":"http://example.com:8080"}`)
	if !strings.HasPrefix(c.next(), `{"id":2,"ok":{"nodes":[{"id":`) {
		t.Fatal("read")
	}
	c.send(`{"id":3,"do":"delays","nodes":[{"id":"测试","proxy":{}}],"url":"","parallel":1,"timeout":30}`)
	c.want(`{"id":3,"on":["测试",-1]}`)
	c.want(`{"id":3,"ok":true}`)
	c.send(`{"id":4,"do":"traffic"}`)
	c.want(`{"id":4,"ok":{"down":0,"up":0}}`)
	c.send(`{"id":5,"do":"fetch","url":"http://secret.invalid","via":true}`)
	c.want(`{"error":"canceled","id":5}`)
	c.send(`{"id":6,"do":"delay","timeout":500}`)
	c.want(`{"id":6,"ok":-1}`)
	c.send(`{"id":7,"do":"get","max":4096}`)
	c.want(`{"error":"canceled","id":7}`)
	c.send(`{"id":8,"do":"bandwidth","proxy":"secret","max":1}`)
	c.want(`{"error":"invalid","id":8}`)
	c.send(`{"id":9,"do":"other"}`)
	c.want(`{"error":"unknown","id":9}`)
	c.send(`{"id":10,"do":"system","on":true,"port":"secret"}`)
	c.want(`{"error":"invalid","id":10}`)
	c.send(`{"id":11,"do":"fetch","url":"bad-secret"}`)
	c.want(`{"error":"unreachable","id":11}`)
}

var trustCover sync.Once

func TestRealityDelayResponses(t *testing.T) {
	cover := httptest.NewTLSServer(http.NotFoundHandler())
	defer cover.Close()
	trustCover.Do(func() {
		roots := x509.NewCertPool()
		roots.AddCert(cover.Certificate())
		t.Setenv("GODEBUG", os.Getenv("GODEBUG")+",x509usefallbackroots=1")
		x509.SetFallbackRoots(roots)
	})
	proxy := fmt.Sprintf(`{"type":"vless","uuid":"local","server":"127.0.0.1","port":%d,"sni":"example.com","reality-opts":{"public-key":"AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA"}}`, cover.Listener.Addr().(*net.TCPAddr).Port)
	c := connect(t, &fakeProxy{})
	c.send(fmt.Sprintf(`{"id":1,"do":"start","port":%d,"proxy":%q}`, cover.Listener.Addr().(*net.TCPAddr).Port, proxy))
	if !strings.HasPrefix(c.next(), `{"id":1,"ok":`) {
		t.Fatal("start")
	}
	c.send(`{"id":2,"do":"delay","url":"http://127.0.0.1:1/","timeout":2000}`)
	c.want(`{"id":2,"ok":-2}`)
	c.send(`{"id":3,"do":"delays","nodes":[{"id":"a","proxy":` + proxy + `}],"url":"http://127.0.0.1:1/","parallel":1,"timeout":2000}`)
	c.want(`{"id":3,"on":["a",-2]}`)
	c.want(`{"id":3,"ok":true}`)
}

func TestFetchCancelAndReorder(t *testing.T) {
	wait, ended := make(chan struct{}), make(chan struct{})
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/wait":
			close(wait)
			<-r.Context().Done()
			close(ended)
		case "/secret":
			w.WriteHeader(403)
		default:
			w.Header().Set("Subscription-Userinfo", "download=2;upload=3;total=9;expire=10")
			w.Header().Set("Profile-Title", "example")
			fmt.Fprint(w, r.UserAgent())
		}
	}))
	t.Cleanup(web.Close)
	c := connect(t, &fakeProxy{})
	c.send(`{"id":1,"do":"fetch","url":"` + web.URL + `/wait"}`)
	await(t, wait)
	c.send(`{"id":2,"do":"fetch","url":"` + web.URL + `","agent":"unit"}`)
	c.want(`{"id":2,"ok":{"body":"unit","expires":10,"name":"example","total":9,"used":5}}`)
	c.send(`{"id":3,"do":"fetch","url":"` + web.URL + `/secret"}`)
	c.want(`{"error":"status:403","id":3}`)
	c.send(`{"id":4,"do":"cancel","of":1}`)
	replies := []string{c.next(), c.next()}
	slices.Sort(replies)
	if !slices.Equal(replies, []string{`{"error":"canceled","id":1}`, `{"id":4,"ok":true}`}) {
		t.Fatal("cancel")
	}
	await(t, ended)
}

func TestSaveCancelAndResume(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.Header.Get("Range") {
		case "":
			io.WriteString(w, "a")
			w.(http.Flusher).Flush()
			<-r.Context().Done()
		case "bytes=1-":
			w.Header().Set("Content-Range", "bytes 1-2/3")
			w.WriteHeader(206)
			io.WriteString(w, "bc")
		default:
			t.Error("断点不符")
		}
	}))
	t.Cleanup(web.Close)
	c := connect(t, &fakeProxy{})
	path := filepath.Join(t.TempDir(), "pkg.part")
	save := func(id int, via bool) {
		c.send(fmt.Sprintf(`{"id":%d,"do":"save","url":%q,"path":%q,"size":3,"via":%t}`, id, web.URL, path, via))
	}
	progress := func(id, bytes int) {
		t.Helper()
		var m struct {
			ID int
			On struct{ Bytes, MS int }
		}
		if json.Unmarshal([]byte(c.next()), &m) != nil || m.ID != id || m.On.Bytes != bytes || m.On.MS < 0 {
			t.Fatal("进度不符", m)
		}
	}
	save(1, true)
	c.want(`{"error":"canceled","id":1}`)
	save(2, false)
	progress(2, 1)
	c.send(`{"id":3,"do":"cancel","of":2}`)
	replies := []string{c.next(), c.next()}
	slices.Sort(replies)
	if !slices.Equal(replies, []string{`{"error":"canceled","id":2}`, `{"id":3,"ok":true}`}) {
		t.Fatal("取消失败")
	}
	save(4, false)
	progress(4, 3)
	c.want(`{"id":4,"ok":{"sha256":"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"}}`)
}

func TestControls(t *testing.T) {
	gate := make(chan struct{})
	p := &fakeProxy{set: func(ctx context.Context, port int) error {
		switch port {
		case 1001:
			select {
			case <-gate:
			case <-ctx.Done():
			}
		case 1003:
			panic("secret")
		case 1004:
			return errors.New("secret")
		}
		return nil
	}}
	c := connect(t, p)
	for i := 1; i <= 4; i++ {
		c.send(fmt.Sprintf(`{"id":%d,"do":"system","on":true,"port":%d}`, i, 1000+i))
	}
	c.send(`{"id":5,"do":"stop"}`)
	c.send(`{"id":6,"do":"cancel","of":2}`)
	c.want(`{"id":6,"ok":true}`)
	c.send(`{"id":7,"do":"running"}`)
	c.want(`{"id":7,"ok":false}`)
	close(gate)
	c.want(`{"id":1,"ok":true}`)
	c.want(`{"error":"canceled","id":2}`)
	c.want(`{"error":"invalid","id":3}`)
	c.want(`{"error":"system-proxy","id":4}`)
	c.want(`{"id":5,"ok":true}`)
	c.close()
	if !slices.Equal(p.ports, []int{0, 1001, 1003, 1004, 0}) {
		t.Fatal(p.ports)
	}
}

func TestBandwidthCancel(t *testing.T) {
	stall, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer stall.Close()
	c := connect(t, &fakeProxy{})
	c.send(fmt.Sprintf(`{"id":1,"do":"bandwidth","proxy":"{\"type\":\"socks5\",\"server\":\"127.0.0.1\",\"port\":%d}","url":"https://127.0.0.1/","max":5000}`, stall.Addr().(*net.TCPAddr).Port))
	for {
		line := c.next()
		if line == `{"id":1,"on":{"bytes":0,"ms":0}}` {
			break
		}
		if !strings.HasPrefix(line, `{"id":1,"on":{"down":`) {
			t.Fatal("progress")
		}
	}
	c.send(`{"id":2,"do":"cancel","of":1}`)
	var canceled, ack bool
	for !canceled || !ack {
		switch line := c.next(); line {
		case `{"error":"canceled","id":1}`:
			canceled = true
		case `{"id":2,"ok":true}`:
			ack = true
		default:
			if canceled || !strings.HasPrefix(line, `{"id":1,"on":`) {
				t.Fatal("progress after completion")
			}
		}
	}
	c.send(`{"id":3,"do":"running"}`)
	c.want(`{"id":3,"ok":false}`)
}

func TestExitDeadline(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		first := true
		p := &fakeProxy{set: func(ctx context.Context, port int) error {
			if first {
				first = false
				return nil
			}
			<-ctx.Done()
			return ctx.Err()
		}}
		c := connect(t, p)
		start := time.Now()
		c.close()
		if time.Since(start) != 5*time.Second {
			t.Fatal("exit deadline")
		}
	})
}

func TestStartAndEOF(t *testing.T) {
	busy, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer busy.Close()
	port := busy.Addr().(*net.TCPAddr).Port
	p := &fakeProxy{}
	c := connect(t, p)
	for run := 1; run <= 2; run++ {
		c.send(fmt.Sprintf(`{"id":%d,"do":"start","port":%d,"proxy":"{\"type\":\"socks5\",\"server\":\"127.0.0.1\",\"port\":1080}"}`, run, port))
		var reply struct {
			ID int
			OK struct{ Port, Run int }
		}
		if json.Unmarshal([]byte(c.next()), &reply) != nil || reply.ID != run || reply.OK.Run != run || reply.OK.Port <= port || reply.OK.Port >= port+20 {
			t.Fatal("start", reply)
		}
		if run == 2 {
			port = reply.OK.Port
		}
	}
	c.send(`{"id":3,"do":"running"}`)
	c.want(`{"id":3,"ok":true}`)
	c.send(fmt.Sprintf(`{"id":4,"do":"system","on":true,"port":%d}`, port))
	c.want(`{"id":4,"ok":true}`)
	if !occupied(port) {
		t.Fatal("not listening")
	}
	c.close()
	if occupied(port) || !slices.Equal(p.ports, []int{0, port, 0}) {
		t.Fatal("EOF cleanup")
	}
}

func TestBadInput(t *testing.T) {
	for _, bad := range []string{`{"id":2,"do":}`, "", `{"id":0}`, `{"id":2,"do":"` + "\xff" + `"}`} {
		p := &fakeProxy{}
		c := connect(t, p)
		c.send(bad)
		await(t, c.done)
		if _, ok := <-c.lines; ok || !slices.Equal(p.ports, []int{0, 0}) {
			t.Fatal("bad input")
		}
	}
}

func TestLineSize(t *testing.T) {
	header := `{"id":1,"do":"hello"}`
	full := header + strings.Repeat(" ", maxLine-len(header))
	for _, extra := range []string{"", " "} {
		n := 0
		in := io.MultiReader(strings.NewReader(full), strings.NewReader(extra+"\n"+header+"\n"))
		readRequests(t.Context(), in, func(request, int) { n++ })
		if extra == "" && n != 2 || extra != "" && n != 0 {
			t.Fatalf("dispatched %d", n)
		}
	}
}
