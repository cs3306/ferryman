//go:build !darwin

package kernel

import (
	"net"

	"github.com/metacubex/mihomo/adapter"
)

var holdTun func() func()
var proxyOptions []adapter.ProxyOption

func binding() bool { return false }

func installSockets()                 {}
func fallbackResolver() *net.Resolver { return net.DefaultResolver }

var directDial = (&net.Dialer{Timeout: directTimeout}).DialContext
