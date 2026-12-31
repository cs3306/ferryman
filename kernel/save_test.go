package kernel

import (
	"crypto/sha256"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"sync/atomic"
	"testing"
	"time"
)

func TestSave(t *testing.T) {
	const data = "abcdef"
	for _, tc := range []struct {
		name, prefix, wantRange     string
		status                      int
		contentRange, body, wantErr string
	}{
		{"完整", "", "", 200, "", data, ""},
		{"续传", "ab", "bytes=2-", 206, "bytes 2-5/6", "cdef", ""},
		{"忽略范围", "old", "bytes=3-", 200, "", data, ""},
		{"本地过长", "old file", "", 200, "", data, ""},
		{"范围失效", "old", "bytes=3-", 416, "", data, ""},
		{"再次拒绝", "old", "bytes=3-", 416, "", "", "status:416"},
		{"范围缺失", "ab", "bytes=2-", 206, "", "cdef", "invalid"},
		{"起点错", "ab", "bytes=2-", 206, "bytes 1-5/6", "cdef", "invalid"},
		{"总长错", "ab", "bytes=2-", 206, "bytes 2-5/7", "cdef", "invalid"},
		{"终点错", "ab", "bytes=2-", 206, "bytes 2-4/6", "cdef", "invalid"},
		{"响应头过长", "", "", 200, "", data + "g", "invalid"},
		{"响应头过短", "", "", 200, "", data[:5], "invalid"},
		{"拒绝", "", "", 403, "", "secret", "status:403"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "缓存 包.part")
			if tc.prefix != "" {
				check(t, os.WriteFile(path, []byte(tc.prefix), 0644))
			}
			var calls atomic.Int32
			web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				want, status := tc.wantRange, tc.status
				if calls.Add(1) == 2 && status == 416 {
					want = ""
					if tc.wantErr == "" {
						status = 200
					}
				}
				if r.Header.Get("Range") != want || r.UserAgent() != "FreeFerry" || r.Referer() != "" {
					t.Error("请求头不符")
				}
				if tc.contentRange != "" {
					w.Header().Set("Content-Range", tc.contentRange)
				}
				w.WriteHeader(status)
				io.WriteString(w, tc.body)
			}))
			defer web.Close()
			sum, err := Save(NewTest(), web.URL, path, int64(len(data)), nil)
			wantCalls := int32(1)
			if tc.status == 416 {
				wantCalls = 2
			}
			if calls.Load() != wantCalls {
				t.Fatal("请求次数", calls.Load())
			}
			b, readErr := os.ReadFile(path)
			check(t, readErr)
			if tc.wantErr != "" {
				if err == nil || err.Error() != tc.wantErr || sum != "" {
					t.Fatal("错误码或摘要不符", err)
				}
				if tc.status == 206 && string(b) != tc.prefix {
					t.Fatal("错误范围破坏了断点")
				}
				return
			}
			check(t, err)
			if string(b) != data || sum != fmt.Sprintf("%x", sha256.Sum256(b)) {
				t.Fatal("文件或摘要不符")
			}
			info, err := os.Stat(path)
			check(t, err)
			if runtime.GOOS != "windows" && info.Mode().Perm() != 0600 {
				t.Fatal(info.Mode())
			}
		})
	}
}

func TestSaveChunked(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.(http.Flusher).Flush()
		io.WriteString(w, r.URL.Path[1:])
	}))
	defer web.Close()
	for _, body := range []string{"ab", "abcd"} {
		path := filepath.Join(t.TempDir(), "pkg.part")
		if sum, err := Save(NewTest(), web.URL+"/"+body, path, 3, nil); err != invalid || sum != "" {
			t.Fatal("分块响应长度", len(body), err)
		}
		info, err := os.Stat(path)
		check(t, err)
		if info.Size() > 3 {
			t.Fatal("写入了多余字节")
		}
	}
}

func TestSaveRedirect(t *testing.T) {
	path := filepath.Join(t.TempDir(), "pkg.part")
	httpServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/start":
			http.Redirect(w, r, "/file", 302)
		case "/file":
			if r.Referer() != "" || r.UserAgent() != "FreeFerry" {
				t.Error("重定向请求头不符")
			}
			io.WriteString(w, "ok")
		case "/other":
			_, port, _ := net.SplitHostPort(r.Host)
			http.Redirect(w, r, "http://localhost:"+port+"/file", 302)
		default:
			t.Error("跟随了降级重定向")
		}
	}))
	defer httpServer.Close()
	_, err := Save(NewTest(), httpServer.URL+"/start", path, 2, nil)
	check(t, err)
	check(t, os.Remove(path))
	var redirected atomic.Bool
	web := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		redirected.Store(true)
		http.Redirect(w, r, httpServer.URL+"/downgrade", 302)
	}))
	web.TLS = localTLS(t)
	web.StartTLS()
	defer web.Close()
	for _, raw := range []string{web.URL, httpServer.URL + "/other", "http://localhost/file", "http://127.0.0.1@localhost/"} {
		if _, err := Save(NewTest(), raw, path, 2, nil); err != unreachable {
			t.Fatal("不应放行", err)
		}
	}
	if !redirected.Load() {
		t.Fatal("未到达 HTTPS 服务器")
	}
	// 下完了没来得及改名的，不用再下一遍，这时服务器关着也行
	check(t, os.WriteFile(path, []byte("ok"), 0600))
	if sum, err := Save(NewTest(), "http://127.0.0.1:1/", path, 2, nil); err != nil || len(sum) != 64 {
		t.Fatal("没认出下完的文件", err)
	}
}

func TestSaveSymlink(t *testing.T) {
	dir := t.TempDir()
	target, path := filepath.Join(dir, "keep"), filepath.Join(dir, "pkg.part")
	check(t, os.WriteFile(target, []byte("old"), 0600))
	if err := os.Symlink(target, path); err != nil {
		t.Skip("无法创建符号链接")
	}
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Error("不应发请求")
	}))
	defer web.Close()
	if _, err := Save(NewTest(), web.URL, path, 2, nil); err == nil {
		t.Fatal("接受了符号链接")
	}
	data, err := os.ReadFile(target)
	check(t, err)
	if link, err := os.Readlink(path); err != nil || link != target || string(data) != "old" {
		t.Fatal("修改了符号链接或目标文件")
	}
}

func TestSaveWriteFailure(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.WriteString(w, "ok")
	}))
	defer web.Close()
	res, err := web.Client().Get(web.URL)
	if err != nil {
		t.Fatal("本地请求失败")
	}
	defer res.Body.Close()
	path := filepath.Join(t.TempDir(), "pkg.part")
	check(t, os.WriteFile(path, nil, 0600))
	f, err := os.Open(path)
	check(t, err)
	defer f.Close()
	d := fileDownload{size: 2, idle: saveIdle, timer: time.NewTimer(saveIdle)}
	defer d.timer.Stop()
	if err := d.write(res, f, 0); err != space {
		t.Fatal("只读文件写入失败", err)
	}
}

type progressFunc func(bytes, ms int64)

func (fn progressFunc) Progress(bytes, ms int64) { fn(bytes, ms) }

func TestSaveCancelAndIdle(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/body" {
			io.WriteString(w, "a")
			w.(http.Flusher).Flush()
		}
		select {
		case <-r.Context().Done():
		case <-time.After(2 * time.Second):
			t.Error("请求没有中止")
		}
	}))
	defer web.Close()
	path := filepath.Join(t.TempDir(), "pkg.part")
	task := NewTest()
	cancel := progressFunc(func(bytes, ms int64) { task.Cancel() })
	if _, err := Save(task, web.URL+"/body", path, 2, cancel); err != canceled {
		t.Fatal("取消", err)
	}
	b, err := os.ReadFile(path)
	check(t, err)
	if string(b) != "a" {
		t.Fatal("没有保留断点")
	}
	for _, stage := range []string{"/headers", "/body"} {
		if _, err := save(t.Context(), nil, web.URL+stage, path, 2, nil, 100*time.Millisecond); err != unreachable {
			t.Fatal("等待超时", stage, err)
		}
	}
}

func TestSessionSaveProgress(t *testing.T) {
	web := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Range", "bytes 2-9/10")
		w.WriteHeader(206)
		for range 8 {
			io.WriteString(w, "x")
			w.(http.Flusher).Flush()
			time.Sleep(40 * time.Millisecond)
		}
	}))
	defer web.Close()
	addr := localServer(t, "shadowsocks", fields{"method": "aes-128-gcm", "password": "pw", "network": "tcp,udp"}, nil)
	s := NewSession(nil)
	check(t, s.Start(string(readOne(t, "ss://aes-128-gcm:pw@"+addr).Proxy), "{}"))
	defer s.Stop()
	path := filepath.Join(t.TempDir(), "pkg.part")
	check(t, os.WriteFile(path, []byte("ab"), 0600))
	var count int
	var lastBytes, lastMS int64
	listener := progressFunc(func(bytes, ms int64) {
		if bytes <= lastBytes || bytes <= 2 || bytes > 10 || ms < 0 || count > 0 && ms-lastMS < 200 {
			t.Error("进度", bytes, ms)
		}
		count++
		lastBytes, lastMS = bytes, ms
	})
	_, err := save(t.Context(), s, web.URL, path, 10, listener, 200*time.Millisecond)
	check(t, err)
	if count < 2 || s.Traffic().Down == 0 {
		t.Fatal("进度或节点流量缺失")
	}
}
