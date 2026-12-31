// Package main is the VPN inside the app: WireGuard with a network stack of its own, and in front of it an HTTP proxy
// that only this process may use. Android is not asked for a VPN and does not know of one, so other apps and the
// phone's settings are left alone.
package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strings"
	"sync"
	"time"

	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

type tunnel struct {
	dev  *device.Device
	net  *netstack.Net
	in   net.Listener
	mu   sync.Mutex
	open map[net.Conn]struct{} // nil once stopped
	dns  map[string]*answer
	// token is what a program has to say to be let in; without one only this process is.
	token string
}

type answer struct {
	once  sync.Once
	at    time.Time
	addrs []netip.Addr
	err   error
}

func addrs(list string) (out []netip.Addr, err error) {
	for _, s := range strings.Split(list, ",") {
		if s == "" {
			continue
		}
		a, err := netip.ParseAddr(s)
		if err != nil {
			return nil, err
		}
		out = append(out, a)
	}
	return
}

// start brings a tunnel up. conf is in WireGuard's own format for programs, addresses and dns are lists with commas.
func start(conf, addresses, dns string, mtu int) (*tunnel, error) {
	return startFor("", conf, addresses, dns, mtu)
}

func startFor(token, conf, addresses, dns string, mtu int) (*tunnel, error) {
	own, err := addrs(addresses)
	if err != nil {
		return nil, err
	}
	servers, err := addrs(dns)
	if err != nil {
		return nil, err
	}
	dev, stack, err := netstack.CreateNetTUN(own, servers, mtu)
	if err != nil {
		return nil, err
	}
	// Silent, so that no address or key can get into the phone's log.
	t := &tunnel{dev: device.NewDevice(dev, conn.NewDefaultBind(), device.NewLogger(device.LogLevelSilent, "")), net: stack, open: map[net.Conn]struct{}{}, dns: map[string]*answer{}, token: token}
	if err = t.dev.IpcSet(conf); err == nil {
		err = t.dev.Up()
	}
	if err == nil {
		t.in, err = net.Listen("tcp4", "127.0.0.1:0")
	}
	if err != nil {
		t.dev.Close()
		return nil, err
	}
	// Otherwise the first page would have to wait for the greeting, and nobody would know whether the server is there.
	for _, l := range strings.Split(conf, "\n") {
		if v, ok := strings.CutPrefix(l, "public_key="); ok {
			var k device.NoisePublicKey
			if k.FromHex(v) == nil {
				if p := t.dev.LookupPeer(k); p != nil {
					p.SendHandshakeInitiation(false)
				}
			}
		}
	}
	go t.serve()
	return t, nil
}

func (t *tunnel) port() int { return t.in.Addr().(*net.TCPAddr).Port }

func (t *tunnel) stop() {
	t.in.Close()
	t.mu.Lock()
	all := t.open
	t.open = nil
	t.mu.Unlock()
	for c := range all {
		c.Close()
	}
	t.dev.Close()
}

// handshake is when the server last proved to be there, in seconds since 1970, or 0.
func (t *tunnel) handshake() string {
	s, _ := t.dev.IpcGet()
	last := "0"
	for _, l := range strings.Split(s, "\n") {
		if v, ok := strings.CutPrefix(l, "last_handshake_time_sec="); ok && v != "0" {
			last = v
		}
	}
	return last
}

// moved is for when the phone has changed its network: the old socket may belong to one that is gone.
func (t *tunnel) moved() { t.dev.BindUpdate() }

// keep remembers a connection until it is closed. False if the tunnel has ended.
func (t *tunnel) keep(c net.Conn) bool {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.open == nil {
		c.Close()
		return false
	}
	t.open[c] = struct{}{}
	return true
}

func (t *tunnel) drop(c net.Conn) {
	c.Close()
	t.mu.Lock()
	delete(t.open, c)
	t.mu.Unlock()
}

// lookup asks the DNS server inside the tunnel, never the phone's. A page asks for the same name many times at once.
func (t *tunnel) lookup(host string) ([]netip.Addr, error) {
	if a, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{a.Unmap()}, nil
	}
	host = strings.ToLower(host)
	t.mu.Lock()
	a := t.dns[host]
	if a == nil || time.Since(a.at) > time.Minute {
		if len(t.dns) > 500 {
			clear(t.dns)
		}
		a = &answer{at: time.Now()}
		t.dns[host] = a
	}
	t.mu.Unlock()
	a.once.Do(func() {
		ctx, done := context.WithTimeout(context.Background(), 15*time.Second)
		defer done()
		var found []string
		found, a.err = t.net.LookupContextHost(ctx, host)
		// Many VPNs have an IPv6 address and no way out with it, so IPv4 goes first.
		for _, four := range []bool{true, false} {
			for _, s := range found {
				if x, err := netip.ParseAddr(s); err == nil && x.Is4() == four {
					a.addrs = append(a.addrs, x)
				}
			}
		}
	})
	if a.err == nil && len(a.addrs) == 0 {
		a.err = errors.New("no address")
	}
	if a.err != nil {
		t.mu.Lock()
		if t.dns[host] == a {
			delete(t.dns, host)
		}
		t.mu.Unlock()
	}
	return a.addrs, a.err
}

func (t *tunnel) dial(host string, port uint16) (net.Conn, error) {
	found, err := t.lookup(host)
	if err != nil {
		return nil, err
	}
	for i, a := range found[:min(len(found), 4)] {
		wait := 5 * time.Second
		if i == min(len(found), 4)-1 {
			wait = 20 * time.Second
		}
		ctx, done := context.WithTimeout(context.Background(), wait)
		var c net.Conn
		c, err = t.net.DialContextTCPAddrPort(ctx, netip.AddrPortFrom(a, port))
		done()
		if err == nil {
			return c, nil
		}
	}
	return nil, err
}
