package kernel

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/metacubex/mihomo/common/convert"
	"gopkg.in/yaml.v2"
)

const (
	maxBody   = 10 << 20
	maxNode   = 64 << 10
	maxNodes  = 5000
	maxDepth  = 24
	maxTokens = 240000
)

var (
	invalid      = errors.New("invalid")
	unrecognized = errors.New("unrecognized")
	tooLarge     = errors.New("too-large")
	canceled     = errors.New("canceled")
	unreachable  = errors.New("unreachable")
)

type fields = map[string]any
type node struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	Protocol string `json:"protocol"`
	Proxy    string `json:"proxy"`
}
type subscription struct {
	Nodes   []node `json:"nodes"`
	Skipped int    `json:"skipped"`
}

var protocols = map[string]string{
	"vless": "VLESS", "vmess": "VMess", "trojan": "Trojan", "ss": "Shadowsocks", "ssr": "ShadowsocksR",
	"hysteria2": "Hysteria2", "tuic": "TUIC", "anytls": "AnyTLS", "wireguard": "WireGuard", "socks5": "SOCKS", "http": "HTTP",
}

func protect(err *error) {
	if recover() != nil {
		*err = invalid
	}
}

func str(v any) string {
	switch v := v.(type) {
	case string:
		return v
	case int, float64, uint64, int64, json.Number:
		return fmt.Sprint(v)
	}
	return ""
}
func obj(v any) fields { m, _ := v.(fields); return m }
func list(v any) []any { a, _ := v.([]any); return a }
func integer(v any) int {
	n, err := strconv.Atoi(str(v))
	if err != nil {
		return -1
	}
	return n
}
func oneOf(v string, values string) bool {
	return v != "" && !strings.Contains(v, " ") && strings.Contains(" "+values+" ", " "+v+" ")
}
func only(p fields, keys string) bool {
	for k := range p {
		if !oneOf(k, keys) {
			return false
		}
	}
	return true
}

// 真实订阅里常带客户端自己的偏好和机场的备注，不认得就去掉，不因为它们丢掉整个节点。
// 会改变握手方式的另外列在 critical 里，那些认不出就不能装作没看见。
func keep(p fields, keys string) {
	for k, v := range p {
		if v == nil || v == "" || !oneOf(k, keys) {
			delete(p, k)
		}
	}
}
func copyKeys(to, from fields, keys string) {
	for k := range strings.FieldsSeq(keys) {
		src, dst, alias := strings.Cut(k, ":")
		if !alias {
			dst = src
		}
		if v, ok := from[src]; ok && v != nil && v != "" {
			to[dst] = v
		}
	}
}
func cleanName(s string) string {
	var out strings.Builder
	count := 0
	for _, r := range s {
		if unicode.IsControl(r) {
			continue
		}
		out.WriteRune(r)
		count++
		if count == 128 {
			break
		}
	}
	return out.String()
}

func decode64(s string) string {
	s = strings.TrimSpace(s)
	if strings.ContainsAny(s, "\r\n \t") {
		s = strings.Map(func(r rune) rune {
			if unicode.IsSpace(r) {
				return -1
			}
			return r
		}, s)
	}
	b, err := convert.TryDecodeBase64(s)
	if err != nil || !utf8.Valid(b) {
		return ""
	}
	return string(b)
}

// 在 json.Unmarshal 分配切片、字典之前限制深度和宽度。
func boundedJSON(s string, dest any) bool {
	depth, tokens := 0, 0
	quoted := false
	for i := 0; i < len(s); i++ {
		c := s[i]
		if quoted {
			if c == '\\' {
				i++
			} else if c == '"' {
				quoted = false
			}
			continue
		}
		switch c {
		case '"':
			quoted = true
		case '{', '[':
			depth++
			tokens++
		case '}', ']':
			depth--
		case ',', ':':
			tokens++
		}
		if depth > maxDepth || tokens > maxTokens {
			return false
		}
	}
	return json.Unmarshal([]byte(s), dest) == nil
}

func Read(body string) (result string, err error) {
	defer protect(&err)
	if len(body) > maxBody {
		return "", tooLarge
	}
	body = strings.TrimLeftFunc(strings.TrimPrefix(body, "\ufeff"), unicode.IsSpace)
	if !strings.Contains(body, ":") {
		body = decode64(body)
	}
	if body == "" || !utf8.ValidString(body) {
		return "", unrecognized
	}
	sub := subscription{Nodes: []node{}}
	if strings.HasPrefix(body, "{") {
		var root map[string]json.RawMessage
		if boundedJSON(body, &root) {
			for _, k := range []string{"proxies", "outbounds", "endpoints", "servers"} {
				if v := root[k]; v != nil {
					var rows []json.RawMessage
					if json.Unmarshal(v, &rows) != nil {
						continue
					}
					for _, raw := range rows {
						if err := sub.add(k, raw); err != nil {
							return "", err
						}
					}
				}
			}
			return sub.finish()
		}
	}
	if yamlDocument(body) {
		b := []byte(body)
		var doc struct{ Proxies []yamlProxy }
		if yaml.CheckLimits(b, maxDepth, maxTokens) != nil || yaml.Unmarshal(b, &doc) != nil {
			return "", unrecognized
		}
		for _, v := range doc.Proxies {
			if err := sub.add("yaml", v.p); err != nil {
				return "", err
			}
		}
	} else {
		for line := range strings.SplitSeq(body, "\n") {
			line = strings.TrimSuffix(strings.TrimLeft(line, " \t"), "\r")
			if !strings.Contains(line, "#") {
				line = strings.TrimRight(line, " \t")
			}
			kind, _, ok := strings.Cut(line, "://")
			if !ok || kind == "" || strings.ContainsAny(kind, " \t#") {
				continue
			}
			if err := sub.add("link", line); err != nil {
				return "", err
			}
		}
	}
	return sub.finish()
}

func (s *subscription) finish() (string, error) {
	if len(s.Nodes)+s.Skipped == 0 {
		return "", unrecognized
	}
	b, err := json.Marshal(s)
	if err != nil {
		return "", invalid
	}
	return string(b), nil
}

func (s *subscription) add(kind string, v any) error {
	p, ignore := parseNode(kind, v)
	if ignore {
		return nil
	}
	if len(s.Nodes)+s.Skipped >= maxNodes {
		return tooLarge
	}
	if p == nil {
		s.Skipped++
		return nil
	}
	name := cleanName(str(p["name"]))
	delete(p, "name")
	b, err := json.Marshal(p)
	if err != nil || len(b) > maxNode {
		s.Skipped++
		return nil
	}
	id := sha256.Sum256(b)
	s.Nodes = append(s.Nodes, node{hex.EncodeToString(id[:]), name, protocols[str(p["type"])], string(b)})
	return nil
}

func yamlDocument(body string) bool {
	for line := range strings.SplitSeq(body, "\n") {
		key, _, ok := strings.Cut(strings.TrimLeft(line, " \t{"), ":")
		if ok && oneOf(strings.Trim(key, " \t\"'"), "proxies proxy-providers proxy-groups rules") {
			return true
		}
	}
	return false
}

type yamlProxy struct{ p fields }

func (y *yamlProxy) UnmarshalYAML(decode func(any) error) error {
	defer func() {
		if recover() != nil {
			y.p = nil
		}
	}()
	var raw map[any]any
	if decode(&raw) != nil {
		return nil
	}
	p := obj(yamlValue(raw))
	// YAML 1.1 会把 yes 和 0123 这类名字、口令当成布尔值或八进制数。
	var text struct {
		Name, Username, Password, Token string
		Reality                         struct {
			ShortID string `yaml:"short-id"`
		} `yaml:"reality-opts"`
	}
	if decode(&text) != nil {
		return nil
	}
	for k, v := range map[string]string{"name": text.Name, "username": text.Username, "password": text.Password, "token": text.Token} {
		if p[k] != nil {
			p[k] = v
		}
	}
	if r := obj(p["reality-opts"]); r["short-id"] != nil {
		r["short-id"] = text.Reality.ShortID
	}
	y.p = p
	return nil
}

func yamlValue(v any) any {
	switch x := v.(type) {
	case map[any]any:
		m := fields{}
		for k, item := range x {
			m[k.(string)] = yamlValue(item)
		}
		return m
	case []any:
		for i, item := range x {
			x[i] = yamlValue(item)
		}
	}
	return v
}

func parseNode(kind string, v any) (p fields, ignore bool) {
	defer func() {
		if recover() != nil {
			p = nil
			ignore = false
		}
	}()
	switch kind {
	case "link":
		line := v.(string)
		if len(line) > maxNode {
			return nil, false
		}
		p, ignore = linkProxy(line)
	case "yaml":
		p = obj(v)
	default:
		raw := v.(json.RawMessage)
		if len(raw) > maxNode || json.Unmarshal(raw, &p) != nil {
			return nil, false
		}
		switch kind {
		case "outbounds", "endpoints":
			p, ignore = singProxy(p)
		case "servers":
			p = sipProxy(p)
		}
	}
	if p == nil || ignore {
		return nil, ignore
	}
	b, err := json.Marshal(p)
	if err != nil || len(b) > maxNode {
		return nil, false
	}
	// 与 Kotlin 回传的 JSON 走完全相同的类型和校验。
	p = nil
	if !boundedJSON(string(b), &p) {
		return nil, false
	}
	out, err := prepare(p)
	if err != nil {
		return nil, false
	}
	if out.borrowed != nil {
		out.borrowed.Close()
	}
	return p, false
}
