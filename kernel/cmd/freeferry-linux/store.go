//go:build linux

package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
)

// Settings 是全部可调的设置。凡是有默认值的项，空字符串或 0 都表示“用默认值”，
// 默认值只写在 defaults() 里，界面和命令行都从那里读。
type Settings struct {
	Port         int      `json:"port"`         // 本地混合代理端口（HTTP 和 SOCKS 共用）
	Web          string   `json:"web"`          // 网页界面监听地址
	BypassChina  bool     `json:"bypassChina"`  // 中国大陆网站直连
	SystemProxy  bool     `json:"systemProxy"`  // 连接时设置 GNOME 系统代理
	RemoteDNS    string   `json:"remoteDNS"`    // 经节点查询的 DNS
	DirectDNS    string   `json:"directDNS"`    // 直连查询的 DNS（大陆域名）
	BootstrapDNS string   `json:"bootstrapDNS"` // 解析节点域名用的 DNS
	ProbeURLs    []string `json:"probeURLs"`    // 测延迟用的地址，按顺序试
	UserAgent    string   `json:"userAgent"`    // 拉订阅时用的 User-Agent
	Selected     string   `json:"selected"`     // 当前选中的节点 id
}

func defaults() Settings {
	return Settings{
		Port: 7890, Web: "127.0.0.1:9099", BypassChina: false, SystemProxy: true,
		ProbeURLs: []string{"https://www.gstatic.com/generate_204", "https://www.cloudflare.com/cdn-cgi/trace"},
		UserAgent: "FreeFerry-Linux",
	}
}

type Sub struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	URL     string `json:"url"`
	Updated int64  `json:"updated"`
	Used    int64  `json:"used"`
	Total   int64  `json:"total"`
	Expires int64  `json:"expires"`
}

// Node 的 Proxy 是节点字段的 JSON 文本，格式与内核 Read 的输出一致。
// Orig 是订阅里的原始内容；手动改过后 Edited 为真，随时可以还原。
type Node struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Protocol string `json:"protocol"`
	Proxy    string `json:"proxy"`
	Sub      string `json:"sub,omitempty"` // 来自哪个订阅，空表示手动添加
	Origin   string `json:"origin,omitempty"`
	Orig     string `json:"orig,omitempty"`
	Edited   bool   `json:"edited,omitempty"`
}

type Data struct {
	Settings Settings `json:"settings"`
	Subs     []Sub    `json:"subs"`
	Nodes    []Node   `json:"nodes"`
}

type Store struct {
	mu   sync.Mutex
	dir  string
	data Data
}

func configDir() (string, error) {
	base := os.Getenv("XDG_CONFIG_HOME")
	if base == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			return "", err
		}
		base = filepath.Join(home, ".config")
	}
	return filepath.Join(base, "freeferry"), nil
}

func openStore(dir string) (*Store, error) {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return nil, err
	}
	s := &Store{dir: dir, data: Data{Settings: defaults()}}
	b, err := os.ReadFile(filepath.Join(dir, "data.json"))
	switch {
	case errors.Is(err, os.ErrNotExist):
	case err != nil:
		return nil, err
	default:
		if err := json.Unmarshal(b, &s.data); err != nil {
			return nil, fmt.Errorf("data.json 读不出来，没有改动它：%w", err)
		}
	}
	s.fill()
	return s, nil
}

// 老文件里缺的设置项补上默认值。
func (s *Store) fill() {
	d := defaults()
	st := &s.data.Settings
	if st.Port == 0 {
		st.Port = d.Port
	}
	if st.Web == "" {
		st.Web = d.Web
	}
	if len(st.ProbeURLs) == 0 {
		st.ProbeURLs = d.ProbeURLs
	}
	if st.UserAgent == "" {
		st.UserAgent = d.UserAgent
	}
}

func writeAtomic(path string, b []byte) error {
	tmp, err := os.CreateTemp(filepath.Dir(path), ".ff-*")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if err := tmp.Chmod(0o600); err != nil {
		return err
	}
	if _, err := tmp.Write(b); err != nil {
		return err
	}
	if err := tmp.Sync(); err != nil {
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), path)
}

// save 要在持有 mu 时调用。
func (s *Store) save() error {
	b, err := json.MarshalIndent(s.data, "", "  ")
	if err != nil {
		return err
	}
	return writeAtomic(filepath.Join(s.dir, "data.json"), b)
}

func (s *Store) update(f func(*Data) error) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	next := s.data
	next.Subs = append([]Sub(nil), s.data.Subs...)
	next.Nodes = append([]Node(nil), s.data.Nodes...)
	if err := f(&next); err != nil {
		return err
	}
	prev := s.data
	s.data = next
	if err := s.save(); err != nil {
		s.data = prev
		return err
	}
	return nil
}

func (s *Store) snapshot() Data {
	s.mu.Lock()
	defer s.mu.Unlock()
	d := s.data
	d.Subs = append([]Sub(nil), s.data.Subs...)
	d.Nodes = append([]Node(nil), s.data.Nodes...)
	return d
}

func (d *Data) node(id string) *Node {
	for i := range d.Nodes {
		if d.Nodes[i].ID == id {
			return &d.Nodes[i]
		}
	}
	return nil
}

func shortID(parts ...string) string {
	h := sha256.New()
	for _, p := range parts {
		h.Write([]byte(p))
		h.Write([]byte{0})
	}
	return hex.EncodeToString(h.Sum(nil))[:16]
}

func randomID() string {
	b := make([]byte, 8)
	rand.Read(b)
	return hex.EncodeToString(b)
}

// 网页令牌：第一次运行时生成，存在配置目录里，只有本用户能读。
func loadToken(dir string) (string, error) {
	p := filepath.Join(dir, "token")
	if b, err := os.ReadFile(p); err == nil && len(b) == 64 {
		return string(b), nil
	}
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	tok := hex.EncodeToString(b)
	return tok, writeAtomic(p, []byte(tok))
}
