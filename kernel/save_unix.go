//go:build unix

package kernel

import "golang.org/x/sys/unix"

const partFlags = unix.O_NOFOLLOW | unix.O_NONBLOCK
