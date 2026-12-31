package helper

import (
	"strconv"
	"strings"
)

const (
	Label   = "app.freeferry.helper"
	Program = "/Library/PrivilegedHelperTools/" + Label
	Plist   = "/Library/LaunchDaemons/" + Label + ".plist"
	Socket  = "/var/run/app.freeferry.sock"
	Open    = "{\"do\":\"open\",\"version\":1}\n"
)

func ValidName(name string) bool {
	n, err := strconv.ParseUint(strings.TrimPrefix(name, "utun"), 10, 32)
	return err == nil && name == "utun"+strconv.FormatUint(n, 10)
}

func Config(uid int) string {
	return `<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>Label</key><string>` + Label + `</string>
<key>ProgramArguments</key><array><string>` + Program + `</string></array>
<key>inetdCompatibility</key><dict><key>Wait</key><false/></dict>
<key>Sockets</key><dict><key>Listener</key><dict>
<key>SockPathName</key><string>` + Socket + `</string>
<key>SockPathMode</key><integer>384</integer>
<key>SockPathOwner</key><integer>` + strconv.Itoa(uid) + `</integer>
</dict></dict>
</dict></plist>
`
}
