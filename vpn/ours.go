//go:build !pc

package main

import (
	"net"
	"os"
	"strconv"
	"syscall"
)

// ours tells whether the other end of a connection is in this process too. Every app on the phone can reach the
// proxy's port, but none can open a socket here. WebView does its networking inside the app, so it passes.
func ours(c net.Conn) bool {
	want := c.RemoteAddr().(*net.TCPAddr)
	d, err := os.Open("/proc/self/fd")
	if err != nil {
		return false
	}
	names, _ := d.Readdirnames(-1)
	d.Close()
	for _, n := range names {
		fd, err := strconv.Atoi(n)
		if err != nil {
			continue
		}
		a, err := syscall.Getsockname(fd)
		if err != nil {
			continue
		}
		var ip net.IP
		port := 0
		switch a := a.(type) {
		case *syscall.SockaddrInet4:
			ip, port = a.Addr[:], a.Port
		case *syscall.SockaddrInet6:
			ip, port = a.Addr[:], a.Port
		}
		if port != want.Port || !ip.Equal(want.IP) {
			continue
		}
		// Another program could hold the same port towards somewhere else.
		p, err := syscall.Getpeername(fd)
		if err != nil {
			continue
		}
		to := c.LocalAddr().(*net.TCPAddr).Port
		switch p := p.(type) {
		case *syscall.SockaddrInet4:
			if p.Port == to {
				return true
			}
		case *syscall.SockaddrInet6:
			if p.Port == to {
				return true
			}
		}
	}
	return false
}
