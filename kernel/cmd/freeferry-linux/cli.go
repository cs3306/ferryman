//go:build linux

package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"time"
)

type client struct{ http *http.Client }

func newClient() (*client, string, error) {
	dir, err := configDir()
	if err != nil {
		return nil, "", err
	}
	sock := socketPath(dir)
	c := &http.Client{Timeout: 150 * time.Second, Transport: &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 2 * time.Second}).DialContext(ctx, "unix", sock)
		},
	}}
	return &client{c}, dir, nil
}

func (c *client) call(method, path string, in any, out any) error {
	var body io.Reader
	if in != nil {
		b, _ := json.Marshal(in)
		body = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, "http://freeferry"+path, body)
	req.Header.Set("X-FF", "1")
	res, err := c.http.Do(req)
	if err != nil {
		return errors.New("连不上主程序，先运行 freeferry-linux serve")
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(res.Body, 32<<20))
	if res.StatusCode >= 300 {
		var e struct{ Error string }
		if json.Unmarshal(b, &e) == nil && e.Error != "" {
			return errors.New(e.Error)
		}
		return fmt.Errorf("主程序返回 %d", res.StatusCode)
	}
	if out != nil {
		return json.Unmarshal(b, out)
	}
	return nil
}

type stateView struct {
	Version  string `json:"version"`
	Settings Settings
	Nodes    []nodeRow
	Status   Status
}

func (c *client) state() (stateView, error) {
	var s stateView
	return s, c.call("GET", "/api/state", nil, &s)
}

func find(nodes []nodeRow, q string) (nodeRow, error) {
	var hit []nodeRow
	for _, n := range nodes {
		if n.ID == q || strings.HasPrefix(n.ID, q) && len(q) >= 4 {
			return n, nil
		}
		if strings.Contains(strings.ToLower(n.Name), strings.ToLower(q)) {
			hit = append(hit, n)
		}
	}
	switch len(hit) {
	case 0:
		return nodeRow{}, fmt.Errorf("没有叫 %q 的节点", q)
	case 1:
		return hit[0], nil
	}
	return nodeRow{}, fmt.Errorf("%q 匹配到 %d 个节点，请写得更具体或用编号", q, len(hit))
}

func human(n int64) string {
	f := float64(n)
	for _, u := range []string{"B", "KB", "MB", "GB"} {
		if f < 1024 {
			return strconv.FormatFloat(f, 'f', 1, 64) + u
		}
		f /= 1024
	}
	return strconv.FormatFloat(f, 'f', 1, 64) + "TB"
}

func delayText(ms int32) string {
	switch {
	case ms == -2:
		return "被拒绝"
	case ms < 0:
		return "不通"
	}
	return strconv.Itoa(int(ms)) + "ms"
}

func settingValue(key, text string) (any, error) {
	d := defaults()
	switch key {
	case "port":
		if text == "" {
			return d.Port, nil
		}
		n, err := strconv.Atoi(text)
		if err != nil {
			return nil, errors.New("port 要写数字")
		}
		return n, nil
	case "bypassChina", "systemProxy":
		b, err := strconv.ParseBool(text)
		if err != nil {
			return nil, errors.New(key + " 要写 true 或 false")
		}
		return b, nil
	case "probeURLs":
		if text == "" {
			return d.ProbeURLs, nil
		}
		return strings.Split(text, ","), nil
	case "web":
		if text == "" {
			return d.Web, nil
		}
	case "userAgent":
		if text == "" {
			return d.UserAgent, nil
		}
	}
	return text, nil
}
