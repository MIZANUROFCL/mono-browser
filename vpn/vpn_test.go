package main

import (
	"bytes"
	"crypto/rand"
	"encoding/base64"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"os/exec"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"golang.org/x/crypto/curve25519"
	"golang.org/x/net/dns/dnsmessage"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun/netstack"
)

func pair() (string, string) {
	k := make([]byte, 32)
	rand.Read(k)
	p, _ := curve25519.X25519(k, curve25519.Basepoint)
	return hex.EncodeToString(k), hex.EncodeToString(p)
}

type far struct {
	net     *netstack.Net
	conf    string
	lookups atomic.Int32
}

// server is the other end: WireGuard, a DNS server which knows "site.test", and a web site.
func server(t testing.TB) *far {
	hers, herPublic := pair()
	mine, myPublic := pair()
	at := netip.MustParseAddr("10.9.0.1")
	d, n, err := netstack.CreateNetTUN([]netip.Addr{at}, nil, 1420)
	if err != nil {
		t.Fatal(err)
	}
	free, _ := net.ListenPacket("udp", ":0")
	port := free.LocalAddr().(*net.UDPAddr).Port
	free.Close()
	dev := device.NewDevice(d, conn.NewDefaultBind(), device.NewLogger(device.LogLevelError, "server "))
	if err = dev.IpcSet(fmt.Sprintf("private_key=%s\nlisten_port=%d\npublic_key=%s\nallowed_ip=10.9.0.2/32\n", hers, port, myPublic)); err != nil {
		t.Fatal(err)
	}
	if err = dev.Up(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(dev.Close)
	f := &far{net: n, conf: fmt.Sprintf("private_key=%s\npublic_key=%s\nendpoint=127.0.0.1:%d\nallowed_ip=0.0.0.0/0\n", mine, herPublic, port)}
	u, err := n.ListenUDPAddrPort(netip.AddrPortFrom(at, 53))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		b := make([]byte, 1500)
		for {
			k, from, err := u.ReadFrom(b)
			if err != nil {
				return
			}
			var m dnsmessage.Message
			if m.Unpack(b[:k]) != nil {
				continue
			}
			f.lookups.Add(1)
			m.Response, m.RecursionAvailable, m.Additionals = true, true, nil
			if q := m.Questions[0]; q.Name.String() != "site.test." {
				m.RCode = dnsmessage.RCodeNameError
			} else if q.Type == dnsmessage.TypeA {
				m.Answers = []dnsmessage.Resource{{Header: dnsmessage.ResourceHeader{Name: q.Name, Class: q.Class, TTL: 60}, Body: &dnsmessage.AResource{A: at.As4()}}}
			}
			out, _ := m.Pack()
			u.WriteTo(out, from)
		}
	}()
	web, err := n.ListenTCPAddrPort(netip.AddrPortFrom(at, 80))
	if err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		fmt.Fprintf(w, "%s %s host=%s from=%s body=%s proxy=%v", r.Method, r.RequestURI, r.Host, strings.Split(r.RemoteAddr, ":")[0], body, r.Header["Proxy-Connection"])
	})
	mux.HandleFunc("/big", func(w http.ResponseWriter, r *http.Request) {
		b := bytes.Repeat([]byte("0123456789abcdef"), 1<<16)
		for i := 0; i < 64; i++ {
			w.Write(b)
		}
	})
	mux.HandleFunc("/hang", func(w http.ResponseWriter, r *http.Request) { <-r.Context().Done() })
	go http.Serve(web, mux)
	return f
}

func client(t testing.TB, f *far) (*tunnel, *http.Client) {
	v, err := start(f.conf, "10.9.0.2", "10.9.0.1", 1280)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(v.stop)
	u, _ := url.Parse(fmt.Sprintf("http://127.0.0.1:%d", v.port()))
	return v, &http.Client{Transport: &http.Transport{Proxy: http.ProxyURL(u)}, Timeout: 40 * time.Second}
}

func get(t testing.TB, c *http.Client, u string) string {
	r, err := c.Get(u)
	if err != nil {
		t.Fatal(err)
	}
	defer r.Body.Close()
	b, err := io.ReadAll(r.Body)
	if err != nil {
		t.Fatal(err)
	}
	return string(b)
}

func TestPagesGoThroughTheTunnel(t *testing.T) {
	f := server(t)
	v, c := client(t, f)
	for i := 0; i < 50 && v.handshake() == "0"; i++ {
		time.Sleep(20 * time.Millisecond)
	}
	if v.handshake() == "0" {
		t.Error("does not greet the server by itself")
	}
	for want, u := range map[string]string{
		"GET /a%2Fb?q=1%20x host=site.test from=10.9.0.2 body= proxy=[]": "http://site.test/a%2Fb?q=1%20x",
		"GET / host=site.test from=10.9.0.2 body= proxy=[]":              "http://site.test",
		"GET /?q host=site.test from=10.9.0.2 body= proxy=[]":            "http://site.test?q",
	} {
		if got := get(t, c, u); got != want {
			t.Errorf("%q", got)
		}
	}
	r, err := c.Post("http://10.9.0.1/form", "text/plain", io.MultiReader(strings.NewReader("in "), strings.NewReader("pieces")))
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(r.Body)
	if !strings.Contains(string(b), "body=in pieces") {
		t.Errorf("%q", b)
	}
	if n := f.lookups.Load(); n != 1 {
		t.Errorf("%d lookups", n)
	}
	if _, err := v.lookup("nowhere.test"); err == nil {
		t.Error("found what is not there")
	}
	if r, err := c.Get("http://nowhere.test/"); err == nil {
		t.Error("a page out of nothing", r.Status)
	}
}

func dialProxy(t *testing.T, v *tunnel, to string) (net.Conn, string) {
	c, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", v.port()))
	if err != nil {
		t.Fatal(err)
	}
	c.SetDeadline(time.Now().Add(30 * time.Second))
	fmt.Fprintf(c, "CONNECT %s HTTP/1.1\r\nHost: %s\r\nProxy-Connection: keep-alive\r\n\r\n", to, to)
	b := make([]byte, 200)
	n, _ := c.Read(b)
	return c, string(b[:n])
}

func TestConnectPassesBothWaysAndEnds(t *testing.T) {
	f := server(t)
	v, _ := client(t, f)
	l, err := f.net.ListenTCPAddrPort(netip.MustParseAddrPort("10.9.0.1:443"))
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		c, _ := l.Accept()
		b, _ := io.ReadAll(c) // Until the client has said that it is done.
		c.Write(bytes.ToUpper(b))
		c.Close()
	}()
	c, said := dialProxy(t, v, "site.test:443")
	if !strings.HasPrefix(said, "HTTP/1.1 200 ") {
		t.Fatal(said)
	}
	c.Write([]byte("hello"))
	c.(*net.TCPConn).CloseWrite()
	if b, err := io.ReadAll(c); string(b) != "HELLO" {
		t.Errorf("%q %v", b, err)
	}
	if _, said = dialProxy(t, v, "nowhere.test:443"); !strings.HasPrefix(said, "HTTP/1.1 502 ") {
		t.Error(said)
	}
}

func TestOtherProgramsAreTurnedAway(t *testing.T) {
	f := server(t)
	v, c := client(t, f)
	get(t, c, "http://site.test/")
	out, err := exec.Command("curl", "-sS", "-m", "5", "--noproxy", "", "-x", fmt.Sprintf("http://127.0.0.1:%d", v.port()), "http://site.test/").CombinedOutput()
	if err == nil || strings.Contains(string(out), "from=") {
		t.Errorf("let in: %s", out)
	}
	if _, ok := err.(*exec.ExitError); !ok {
		t.Error("curl did not run", err)
	}
}

func TestAWordLetsProgramsIn(t *testing.T) {
	f := server(t)
	v, err := startFor("word", f.conf, "10.9.0.2", "10.9.0.1", 1280)
	if err != nil {
		t.Fatal(err)
	}
	defer v.stop()
	for word, ok := range map[string]bool{"mono:word@": true, "mono:wrong@": false, "": false} {
		out, err := exec.Command("curl", "-sS", "-m", "10", "--noproxy", "", "-x", fmt.Sprintf("http://%s127.0.0.1:%d", word, v.port()), "http://site.test/").CombinedOutput()
		if _, bad := err.(*exec.ExitError); err != nil && !bad {
			t.Fatal(err)
		}
		if strings.Contains(string(out), "from=10.9.0.2") != ok {
			t.Errorf("%q: %s", word, out)
		}
	}
}

// TestServeForPC is no test but the server for those in pc/: it writes a client's .conf file to $MONO_SERVE and waits.
func TestServeForPC(t *testing.T) {
	to := os.Getenv("MONO_SERVE")
	if to == "" {
		t.Skip()
	}
	f := server(t)
	m := map[string]string{}
	for _, l := range strings.Split(f.conf, "\n") {
		k, v, _ := strings.Cut(l, "=")
		m[k] = v
	}
	b64 := func(h string) string { b, _ := hex.DecodeString(h); return base64.StdEncoding.EncodeToString(b) }
	os.WriteFile(to, []byte(fmt.Sprintf("[Interface]\nPrivateKey = %s\nAddress = 10.9.0.2/32\nDNS = 10.9.0.1\n\n[Peer]\nPublicKey = %s\nAllowedIPs = 0.0.0.0/0\nEndpoint = %s\n", b64(m["private_key"]), b64(m["public_key"]), m["endpoint"])), 0o600)
	time.Sleep(180 * time.Second)
}

func TestStopCutsEverything(t *testing.T) {
	f := server(t)
	v, c := client(t, f)
	get(t, c, "http://site.test/")
	done := make(chan error)
	go func() { _, err := c.Get("http://site.test/hang"); done <- err }()
	time.Sleep(300 * time.Millisecond)
	v.stop()
	select {
	case err := <-done:
		if err == nil {
			t.Error("still answered")
		}
	case <-time.After(3 * time.Second):
		t.Error("still open")
	}
	if _, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", v.port())); err == nil {
		t.Error("still listening")
	}
}

func TestGoesOnAfterTheNetworkChanged(t *testing.T) {
	f := server(t)
	v, c := client(t, f)
	get(t, c, "http://site.test/")
	v.moved()
	get(t, c, "http://site.test/")
}

func TestBadInputIsRefused(t *testing.T) {
	f := server(t)
	for _, x := range [][3]string{{"nonsense", "10.9.0.2", ""}, {f.conf, "x", ""}, {f.conf, "10.9.0.2", "x"}} {
		if v, err := start(x[0], x[1], x[2], 1280); err == nil {
			v.stop()
			t.Error("took", x)
		}
	}
	v, _ := client(t, f)
	for _, s := range []string{"\r\n\r\n", "GET\r\n\r\n", "GET / HTTP/1.1\r\n\r\n", "CONNECT site.test HTTP/1.1\r\n\r\n", "GET ftp://site.test/ HTTP/1.1\r\n\r\n", "\x00\xff\r\n\r\n"} {
		c, _ := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", v.port()))
		io.WriteString(c, s)
		c.(*net.TCPConn).CloseWrite()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		if b, err := io.ReadAll(c); len(b) > 0 || err != nil && strings.Contains(err.Error(), "timeout") {
			t.Errorf("%q: %q %v", s, b, err)
		}
	}
}

func TestManyAtOnce(t *testing.T) {
	f := server(t)
	_, c := client(t, f)
	errs := make(chan error)
	for i := 0; i < 60; i++ {
		go func() {
			r, err := c.Get(fmt.Sprintf("http://site.test/%d", i))
			if err == nil {
				b, _ := io.ReadAll(r.Body)
				if !strings.HasPrefix(string(b), fmt.Sprintf("GET /%d ", i)) {
					err = fmt.Errorf("%q", b)
				}
			}
			errs <- err
		}()
	}
	for i := 0; i < 60; i++ {
		if err := <-errs; err != nil {
			t.Error(err)
		}
	}
}

func BenchmarkDownload(b *testing.B) {
	f := server(b)
	_, c := client(b, f)
	b.SetBytes(64 << 20)
	for i := 0; i < b.N; i++ {
		if n := len(get(b, c, "http://site.test/big")); n != 64<<20 {
			b.Fatal(n)
		}
	}
}
