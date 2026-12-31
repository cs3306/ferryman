package kernel

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"syscall"
	"time"
)

const saveIdle = 30 * time.Second

var (
	space       = errors.New("space")
	restartPart = errors.New("restart")
)

func Save(t *Test, url, path string, size int64, listener ProgressListener) (string, error) {
	return t.save(nil, url, path, size, listener)
}

func (s *Session) Save(t *Test, url, path string, size int64, listener ProgressListener) (string, error) {
	return t.save(s, url, path, size, listener)
}

func (t *Test) save(s *Session, url, path string, size int64, listener ProgressListener) (string, error) {
	if t == nil {
		return "", invalid
	}
	ctx, end := t.begin()
	if end == nil {
		return "", invalid
	}
	defer end()
	return save(ctx, s, url, path, size, listener, saveIdle)
}

func saveURL(req *http.Request) bool {
	host := req.URL.Hostname()
	return req.URL.Scheme == "https" || req.URL.Scheme == "http" && (host == "127.0.0.1" || host == "::1")
}

type fileDownload struct {
	size     int64
	listener ProgressListener
	idle     time.Duration
	timer    *time.Timer
}

func save(ctx context.Context, via *Session, url, path string, size int64, listener ProgressListener, idle time.Duration) (sum string, err error) {
	defer protect(&err)
	if ctx.Err() != nil {
		return "", canceled
	}
	if size <= 0 || size > 300<<20 || path == "" {
		return "", invalid
	}
	var e *engine
	parent := ctx
	if via != nil {
		r, sessionCtx, done := via.probeContext(ctx)
		if r == nil {
			return "", canceled
		}
		defer done()
		parent, e = sessionCtx, r.engine
	}
	// 超时只取消网络请求，和用户取消分开报错。
	netCtx, cancel := context.WithCancel(parent)
	defer cancel()
	req, err := request(netCtx, url, false)
	if err != nil || !saveURL(req) {
		return "", unreachable
	}
	req.Header.Set("User-Agent", "FreeFerry")
	tr, closeTransport := transport(netCtx, e, "proxy")
	defer closeTransport()
	d := fileDownload{size, listener, idle, time.AfterFunc(idle, cancel)}
	defer d.timer.Stop()
	client := &http.Client{Transport: tr, CheckRedirect: func(req *http.Request, via []*http.Request) error {
		if !saveURL(req) {
			return unreachable
		}
		d.timer.Reset(idle)
		return redirect(req, via)
	}}
	for fresh := false; ; fresh = true {
		sum, err = d.part(client, req, path, fresh)
		if ctx.Err() != nil {
			return "", canceled
		}
		if netCtx.Err() != nil {
			return "", publicError(parent, netCtx.Err())
		}
		if err != restartPart {
			return sum, err
		}
		if fresh {
			return "", invalid
		}
		if os.Remove(path) != nil {
			return "", space
		}
		req.Header.Del("Range")
	}
}

func (d *fileDownload) part(client *http.Client, req *http.Request, path string, fresh bool) (sum string, err error) {
	flags := os.O_CREATE | os.O_RDWR | partFlags
	if fresh {
		flags |= os.O_EXCL
	}
	f, err := os.OpenFile(path, flags, 0600)
	if errors.Is(err, syscall.ELOOP) {
		return "", invalid
	}
	if err != nil {
		return "", space
	}
	defer func() {
		if f.Close() != nil {
			sum, err = "", space
		}
	}()
	info, err := f.Stat()
	if err != nil || !info.Mode().IsRegular() {
		return "", invalid
	}
	if f.Chmod(0600) != nil {
		return "", space
	}
	offset := info.Size()
	if offset > d.size {
		return "", restartPart
	}
	// 上次下完了没来得及改名
	if offset == d.size {
		h := sha256.New()
		if _, err := io.Copy(h, f); err != nil {
			return "", space
		}
		return hex.EncodeToString(h.Sum(nil)), nil
	}
	if offset > 0 {
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", offset))
	}
	d.timer.Reset(d.idle)
	res, err := client.Do(req)
	if err != nil {
		return "", unreachable
	}
	defer res.Body.Close()
	d.timer.Reset(d.idle)
	switch res.StatusCode {
	case http.StatusOK:
		if offset != 0 && f.Truncate(0) != nil {
			return "", space
		}
		offset = 0
	case http.StatusPartialContent:
		ranges := res.Header.Values("Content-Range")
		want := fmt.Sprintf("bytes %d-%d/%d", offset, d.size-1, d.size)
		if offset >= d.size || len(ranges) != 1 || !strings.EqualFold(ranges[0], want) {
			return "", invalid
		}
	default:
		if res.StatusCode == http.StatusRequestedRangeNotSatisfiable && !fresh {
			return "", restartPart
		}
		return "", fmt.Errorf("status:%d", res.StatusCode)
	}
	if res.ContentLength >= 0 && res.ContentLength != d.size-offset {
		return "", invalid
	}
	// 只有服务器同意续传，才需要读旧文件。读完刚好从断点写起。
	h := sha256.New()
	if offset != 0 {
		if _, err := io.CopyN(h, f, offset); err != nil {
			return "", space
		}
	}
	if err := d.write(res, io.MultiWriter(f, h), offset); err != nil {
		return "", err
	}
	d.timer.Stop()
	// 延迟分配的文件系统可能到这时才报磁盘满。
	if f.Sync() != nil {
		return "", space
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

func (d *fileDownload) write(res *http.Response, out io.Writer, offset int64) error {
	start := time.Now()
	var last time.Time
	buf := make([]byte, 64<<10)
	ctx := res.Request.Context()
	for ctx.Err() == nil {
		// 多看一个字节，不能把超长的分块响应当作成功。
		n, err := res.Body.Read(buf[:min(int64(len(buf)), d.size-offset+1)])
		if n > 0 {
			d.timer.Reset(d.idle)
			offset += int64(n)
			if offset > d.size {
				return invalid
			}
			if _, err := out.Write(buf[:n]); err != nil {
				return space
			}
			if d.listener != nil && time.Since(last) >= 200*time.Millisecond {
				last = time.Now()
				d.listener.Progress(offset, last.Sub(start).Milliseconds())
			}
		}
		if err == io.EOF {
			if offset != d.size {
				return invalid
			}
			return nil
		}
		if err != nil {
			return unreachable
		}
	}
	return unreachable
}
