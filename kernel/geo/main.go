// 在 kernel 下执行 go run ./geo。
package main

import (
	"fmt"
	"os"
	"strings"

	"github.com/xtls/xray-core/common/geodata"
	"google.golang.org/protobuf/proto"
)

func check(err error) {
	if err != nil {
		panic(err)
	}
}

func read(name string, m proto.Message) {
	b, err := os.ReadFile("../geo-src/" + name + ".dat")
	check(err)
	check(proto.Unmarshal(b, m))
}

func write(name string, m proto.Message) {
	b, err := proto.Marshal(m)
	check(err)
	check(os.WriteFile("data/"+name+".dat", b, 0644))
}

func main() {
	var all, sites geodata.GeoSiteList
	read("dlc", &all)
	for _, s := range all.Entry {
		// dlc 编译时已展开 include，匹配整类时不需要属性。
		if strings.EqualFold(s.Code, "CN") {
			for _, d := range s.Domain {
				d.Attribute = nil
			}
			sites.Entry = append(sites.Entry, s)
			fmt.Println(s.Code, len(s.Domain))
		}
	}
	var src, ips geodata.GeoIPList
	read("geoip-only-cn-private", &src)
	for _, s := range src.Entry {
		switch strings.ToUpper(s.Code) {
		case "CN", "PRIVATE":
			ips.Entry = append(ips.Entry, s)
			fmt.Println(s.Code, len(s.Cidr))
		}
	}
	if len(sites.Entry) != 1 || len(ips.Entry) != 2 {
		panic("缺少国内或内网表")
	}
	check(os.MkdirAll("data", 0755))
	write("geosite", &sites)
	write("geoip", &ips)
}
