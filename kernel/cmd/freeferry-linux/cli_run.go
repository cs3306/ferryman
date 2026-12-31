//go:build linux

package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"sort"
	"strings"
	"time"
)

func cli(cmd string, args []string) error {
	c, dir, err := newClient()
	if err != nil {
		return err
	}
	switch cmd {
	case "status":
		s, err := c.state()
		if err != nil {
			return err
		}
		fmt.Println("内核：", s.Version)
		if !s.Status.Running {
			fmt.Println("状态： 未连接")
		} else {
			name := s.Status.NodeID
			for _, n := range s.Nodes {
				if n.ID == name {
					name = n.Name
				}
			}
			fmt.Printf("状态： 已连接 %s\n本地代理： 127.0.0.1:%d（HTTP 和 SOCKS5）\n系统代理： %s\n已连接： %s\n流量： 下载 %s  上传 %s（自上次查询）\n",
				name, s.Status.Port, s.Status.SystemProxy, time.Since(time.Unix(s.Status.Since, 0)).Round(time.Second), human(s.Status.Down), human(s.Status.Up))
		}
		if s.Status.Error != "" {
			fmt.Println("提示：", s.Status.Error)
		}
	case "nodes":
		s, err := c.state()
		if err != nil {
			return err
		}
		for _, n := range s.Nodes {
			mark, edit := " ", ""
			if n.ID == s.Settings.Selected {
				mark = "*"
			}
			if n.Edited {
				edit = " [已改]"
			}
			fmt.Printf("%s %s  %-10s %s  (%s:%d)%s\n", mark, n.ID[:8], n.Protocol, n.Name, n.Server, n.Port, edit)
		}
		fmt.Printf("共 %d 个节点\n", len(s.Nodes))
	case "start":
		id := ""
		if len(args) > 0 {
			s, err := c.state()
			if err != nil {
				return err
			}
			n, err := find(s.Nodes, strings.Join(args, " "))
			if err != nil {
				return err
			}
			id = n.ID
		}
		var st Status
		if err := c.call("POST", "/api/start", map[string]string{"node": id}, &st); err != nil {
			return err
		}
		fmt.Printf("已连接，本地代理 127.0.0.1:%d，系统代理：%s\n", st.Port, st.SystemProxy)
		if st.Error != "" {
			fmt.Println("提示：", st.Error)
		}
	case "stop":
		if err := c.call("POST", "/api/stop", nil, nil); err != nil {
			return err
		}
		fmt.Println("已断开，系统代理已还原")
	case "test":
		return testCmd(c, args)
	case "sub":
		return subCmd(c, args)
	case "import":
		if len(args) != 1 {
			return errors.New("用法：import <文件|->")
		}
		var b []byte
		if args[0] == "-" {
			b, err = io.ReadAll(io.LimitReader(os.Stdin, 12<<20))
		} else {
			b, err = os.ReadFile(args[0])
		}
		if err != nil {
			return err
		}
		var r struct{ Added, Skipped int }
		if err := c.call("POST", "/api/import", map[string]string{"body": string(b)}, &r); err != nil {
			return err
		}
		fmt.Printf("导入 %d 个节点，%d 个用不了被跳过\n", r.Added, r.Skipped)
	case "get":
		s, err := c.state()
		if err != nil {
			return err
		}
		b, _ := json.MarshalIndent(s.Settings, "", "  ")
		fmt.Println(string(b))
	case "set":
		if len(args) != 2 {
			return errors.New("用法：set <项> <值>")
		}
		v, err := settingValue(args[0], args[1])
		if err != nil {
			return err
		}
		if err := c.call("PUT", "/api/settings", map[string]any{args[0]: v}, nil); err != nil {
			return err
		}
		fmt.Println("已保存。端口、DNS 等设置在下次连接时生效；网页地址要重启主程序。")
	case "env":
		s, err := c.state()
		if err != nil {
			return err
		}
		p := fmt.Sprintf("127.0.0.1:%d", s.Settings.Port)
		fmt.Printf("export http_proxy=http://%[1]s https_proxy=http://%[1]s all_proxy=socks5h://%[1]s no_proxy=localhost,127.0.0.0/8,::1\n", p)
	case "open":
		s, err := c.state()
		if err != nil {
			return err
		}
		tok, err := loadToken(dir)
		if err != nil {
			return err
		}
		u := "http://" + s.Settings.Web + "/?token=" + tok
		if x, err := exec.LookPath("xdg-open"); err == nil && os.Getenv("DISPLAY")+os.Getenv("WAYLAND_DISPLAY") != "" {
			exec.Command(x, u).Start()
			fmt.Println("已在浏览器打开")
			return nil
		}
		fmt.Println(u)
	default:
		return fmt.Errorf("不认识的命令 %q，运行 freeferry-linux help 看用法", cmd)
	}
	return nil
}

func testCmd(c *client, args []string) error {
	in := map[string]any{}
	s, err := c.state()
	if err != nil {
		return err
	}
	if len(args) > 0 {
		n, err := find(s.Nodes, strings.Join(args, " "))
		if err != nil {
			return err
		}
		in["nodes"] = []string{n.ID}
	}
	var res map[string]int32
	fmt.Println("测速中，最多等 90 秒……")
	if err := c.call("POST", "/api/delays", in, &res); err != nil {
		return err
	}
	rows := append([]nodeRow(nil), s.Nodes...)
	sort.SliceStable(rows, func(i, j int) bool {
		a, b := res[rows[i].ID], res[rows[j].ID]
		if (a < 0) != (b < 0) {
			return b < 0
		}
		return a < b
	})
	for _, n := range rows {
		if ms, ok := res[n.ID]; ok {
			fmt.Printf("%7s  %s\n", delayText(ms), n.Name)
		}
	}
	return nil
}

func subCmd(c *client, args []string) error {
	usage := errors.New("用法：sub add <链接> [名称] | sub refresh")
	if len(args) == 0 {
		return usage
	}
	switch args[0] {
	case "add":
		if len(args) < 2 {
			return usage
		}
		in := map[string]string{"url": args[1]}
		if len(args) > 2 {
			in["name"] = strings.Join(args[2:], " ")
		}
		var r struct{ Added, Skipped int }
		if err := c.call("POST", "/api/subs", in, &r); err != nil {
			return err
		}
		fmt.Printf("已添加，导入 %d 个节点，%d 个用不了被跳过\n", r.Added, r.Skipped)
	case "refresh":
		var r struct {
			Added, Kept, Skipped int
			Failed               []string
		}
		if err := c.call("POST", "/api/subs/refresh", nil, &r); err != nil {
			return err
		}
		fmt.Printf("新增 %d 个，保留你改过的 %d 个，跳过 %d 个\n", r.Added, r.Kept, r.Skipped)
		for _, f := range r.Failed {
			fmt.Println("失败：", f)
		}
	default:
		return usage
	}
	return nil
}
