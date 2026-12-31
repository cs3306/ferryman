// Get 与迟到拨号的处理改写自 AndroidLibXrayLite（LGPL-3.0）。
package kernel

import (
	"compress/gzip"
	"context"
	"errors"
	"io"
	"math"
	"mime"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/transport/internet/tagged"
)

type Download struct {
	Body, Name           string
	Used, Total, Expires int64
}

func metadata(h http.Header) *Download {
	d := &Download{Used: -1, Total: -1, Expires: -1}
	nums := map[string]int64{}
	for field := range strings.SplitSeq(h.Get("Subscription-Userinfo"), ";") {
		key, value, ok := strings.Cut(field, "=")
		if !ok {
			continue
		}
		k := strings.ToLower(strings.TrimSpace(key))
		n, err := strconv.ParseInt(strings.TrimSpace(value), 10, 64)
		if _, dup := nums[k]; dup || err != nil || n < 0 {
			n = -1
		}
		nums[k] = n
	}
	up, u := nums["upload"]
	down, v := nums["download"]
	if u && v && up >= 0 && down >= 0 && up <= math.MaxInt64-down {
		d.Used = up + down
	}
	if n, ok := nums["total"]; ok {
		d.Total = n
	}
	if n, ok := nums["expire"]; ok && n <= 253402300799 {
		d.Expires = n
	}
	title := strings.TrimSpace(h.Get("Profile-Title"))
	if len(title) >= 7 && strings.EqualFold(title[:7], "base64:") {
		title = decode64(title[7:])
	}
	if title == "" {
		_, params, _ := mime.ParseMediaType(h.Get("Content-Disposition"))
		title = params["filename"]
	}
	d.Name = cleanName(title)
	return d
}

func request(ctx context.Context, raw string, secure bool) (*http.Request, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, raw, nil)
	if err != nil || req.URL.Hostname() == "" || req.URL.User != nil || req.URL.Scheme != "https" && (secure || req.URL.Scheme != "http") {
		return nil, unreachable
	}
	return req, nil
}
func redirect(req *http.Request, via []*http.Request) error {
	if len(via) > 5 || req.URL.User != nil || req.URL.Scheme != "https" && (req.URL.Scheme != "http" || via[len(via)-1].URL.Scheme == "https") {
		return unreachable
	}
	req.Header.Del("Referer")
	return nil
}

const directTimeout = 10 * time.Second

func transport(ctx context.Context, e *engine, tag string) (*http.Transport, func()) {
	tr := &http.Transport{MaxResponseHeaderBytes: 64 << 10, TLSHandshakeTimeout: 10 * time.Second, DisableCompression: true, MaxIdleConnsPerHost: 1}
	if e == nil {
		tr.DialContext = directDial
		return tr, tr.CloseIdleConnections
	}
	// net/http 可在请求返回后才开始拨号，且它传的上下文不随请求取消。
	var gate sync.Mutex
	tr.DialContext = func(_ context.Context, network, addr string) (conn net.Conn, err error) {
		defer protect(&err)
		gate.Lock()
		defer gate.Unlock()
		if e == nil || ctx.Err() != nil {
			return nil, canceled
		}
		dest, err := xnet.ParseDestination("tcp:" + addr)
		if err != nil {
			return nil, unreachable
		}
		return tagged.DialTaggedOutbound(ctx, e.Dispatcher, dest, tag)
	}
	return tr, func() {
		gate.Lock()
		e = nil
		gate.Unlock()
		tr.CloseIdleConnections()
	}
}

func publicError(ctx context.Context, err error) error {
	if errors.Is(ctx.Err(), context.Canceled) {
		return canceled
	}
	if err != nil {
		return unreachable
	}
	return nil
}
func readBounded(r io.Reader, maxBytes int64) (string, error) {
	b, err := io.ReadAll(io.LimitReader(r, maxBytes+1))
	if int64(len(b)) > maxBytes {
		return "", tooLarge
	}
	if err != nil {
		return "", unreachable
	}
	return string(b), nil
}

func download(parent context.Context, e *engine, raw, ua string) (d *Download, err error) {
	defer func() {
		if recover() != nil {
			d = nil
			err = unreachable
		}
	}()
	ctx, cancel := context.WithTimeout(parent, 25*time.Second)
	defer cancel()
	req, err := request(ctx, raw, false)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", ua)
	req.Header.Set("Accept-Encoding", "gzip")
	tr, closeTransport := transport(ctx, e, "proxy")
	defer closeTransport()
	if e != nil {
		tr.ResponseHeaderTimeout = 10 * time.Second
	}
	client := http.Client{Transport: tr, CheckRedirect: redirect}
	res, err := client.Do(req)
	if err != nil {
		return nil, publicError(ctx, err)
	}
	defer res.Body.Close()
	if res.StatusCode < 200 || res.StatusCode >= 300 {
		return nil, errors.New("status:" + strconv.Itoa(res.StatusCode))
	}
	if res.ContentLength > maxBody {
		return nil, tooLarge
	}
	d = metadata(res.Header)
	limited := &io.LimitedReader{R: res.Body, N: maxBody + 1}
	var r io.Reader = limited
	switch strings.ToLower(res.Header.Get("Content-Encoding")) {
	case "", "identity":
	case "gzip":
		gz, err := gzip.NewReader(r)
		if err != nil {
			return nil, publicError(ctx, err)
		}
		defer gz.Close()
		r = gz
	default:
		return nil, unreachable
	}
	d.Body, err = readBounded(r, maxBody)
	if err == tooLarge || limited.N == 0 {
		return nil, tooLarge
	}
	if err != nil {
		return nil, publicError(ctx, err)
	}
	return d, nil
}
func Fetch(url, userAgent string) (*Download, error) {
	return download(context.Background(), nil, url, userAgent)
}
func (s *Session) Fetch(url, userAgent string) (*Download, error) {
	r := s.probe()
	if r == nil {
		return nil, canceled
	}
	defer r.probes.Done()
	return download(r.ctx, r.engine, url, userAgent)
}

func probeGET(ctx context.Context, e *engine, raw string, read func(io.Reader) error) (err error) {
	defer protect(&err)
	req, err := request(ctx, raw, true)
	if err != nil {
		return err
	}
	tr, closeTransport := transport(ctx, e, "proxy")
	defer closeTransport()
	tr.DisableKeepAlives = true
	res, err := tr.RoundTrip(req)
	if err != nil {
		return publicError(ctx, err)
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return unreachable
	}
	return read(res.Body)
}

func (s *Session) Get(url string, maxBytes int32) (string, error) {
	if maxBytes <= 0 {
		return "", invalid
	}
	r := s.probe()
	if r == nil {
		return "", canceled
	}
	defer r.probes.Done()
	return r.get(r.ctx, url, maxBytes)
}

func (r *running) get(parent context.Context, url string, maxBytes int32) (string, error) {
	ctx, cancel := context.WithTimeout(parent, 8*time.Second)
	defer cancel()
	var body string
	err := probeGET(ctx, r.engine, url, func(rd io.Reader) error {
		var err error
		body, err = readBounded(rd, int64(maxBytes))
		return err
	})
	return body, err
}
