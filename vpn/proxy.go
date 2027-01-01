package main

import (
	"bufio"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"io"
	"net"
	"net/url"
	"strconv"
	"strings"
	"time"
)

func (t *tunnel) serve() {
	for {
		c, err := t.in.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil {
			time.Sleep(50 * time.Millisecond) // Too many open files, for instance.
			continue
		}
		go func() {
			if t.keep(c) {
				defer t.drop(c)
				if t.token != "" || ours(c) {
					t.handle(c)
				}
			}
		}()
	}
}

// allowed looks for the word which only the browser knows. On a computer any program can reach the proxy's port.
func (t *tunnel) allowed(lines []string) bool {
	want := "Basic " + base64.StdEncoding.EncodeToString([]byte("mono:"+t.token))
	for _, l := range lines {
		name, v, _ := strings.Cut(l, ":")
		if strings.EqualFold(name, "proxy-authorization") && subtle.ConstantTimeCompare([]byte(strings.TrimSpace(v)), []byte(want)) == 1 {
			return true
		}
	}
	return false
}

// head reads up to the empty line, without it.
func head(r *bufio.Reader) (lines []string, err error) {
	for size := 0; ; {
		l, err := r.ReadString('\n')
		if err != nil {
			return nil, err
		}
		if size += len(l); size > 1<<20 {
			return nil, errors.New("too long")
		}
		if l = strings.TrimRight(l, "\r\n"); l == "" {
			if len(lines) == 0 {
				continue
			}
			return lines, nil
		}
		lines = append(lines, l)
	}
}

// once makes a message say that its connection serves for it alone.
func once(lines []string) string {
	var b strings.Builder
	for i, l := range lines {
		name, _, _ := strings.Cut(strings.ToLower(l), ":")
		if i > 0 && (name == "connection" || name == "keep-alive" || strings.HasPrefix(name, "proxy-")) {
			continue
		}
		b.WriteString(l + "\r\n")
	}
	b.WriteString("Connection: close\r\n\r\n")
	return b.String()
}

func (t *tunnel) handle(c net.Conn) {
	r := bufio.NewReader(c)
	c.SetReadDeadline(time.Now().Add(5 * time.Minute)) // WebView opens some ahead of need.
	lines, err := head(r)
	if err != nil {
		return
	}
	c.SetReadDeadline(time.Time{})
	first := strings.Split(lines[0], " ")
	if len(first) != 3 {
		return
	}
	if t.token != "" && !t.allowed(lines[1:]) {
		io.WriteString(c, "HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"mono\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
		return
	}
	// A computer's browser says the word once before anything else, as some of its requests cannot be asked for it.
	if t.token != "" && strings.HasPrefix(lines[0], "GET http://mono.invalid/ ") {
		io.WriteString(c, "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
		return
	}
	connect := first[0] == "CONNECT"
	target := first[1]
	path := ""
	if !connect {
		u, err := url.Parse(target)
		if err != nil || u.Scheme != "http" || u.Host == "" {
			return
		}
		// Sent on as it came: parsing and writing again could change it.
		path = target[len("http://"):]
		if i := strings.IndexAny(path, "/?"); i < 0 {
			path = "/"
		} else if path = path[i:]; path[0] == '?' {
			path = "/" + path
		}
		target = u.Host
		if u.Port() == "" {
			target += ":80"
		}
	}
	host, p, err := net.SplitHostPort(target)
	port, err2 := strconv.ParseUint(p, 10, 16)
	if err != nil || err2 != nil {
		return
	}
	s, err := t.dial(host, uint16(port))
	if err != nil {
		// Without an answer WebView shows an error; the text of one would be taken for the page.
		if connect {
			io.WriteString(c, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
		}
		return
	}
	if !t.keep(s) {
		return
	}
	defer t.drop(s)
	if connect {
		io.WriteString(c, "HTTP/1.1 200 OK\r\n\r\n")
		pipe(c, r, s, s)
		return
	}
	lines[0] = first[0] + " " + path + " " + first[2]
	if _, err = io.WriteString(s, once(lines)); err != nil {
		return
	}
	go func() { io.Copy(s, r) }() // The body. Ends with the connection.
	from := bufio.NewReader(s)
	for {
		lines, err := head(from)
		if err != nil {
			return
		}
		if f := strings.Fields(lines[0]); len(f) > 1 && len(f[1]) == 3 && f[1][0] == '1' {
			io.WriteString(c, strings.Join(lines, "\r\n")+"\r\n\r\n") // "Continue"; the answer proper is still to come.
			continue
		}
		io.WriteString(c, once(lines))
		break
	}
	io.Copy(c, from)
}

// pipe passes everything on in both directions until both are done, or one breaks.
func pipe(a net.Conn, fromA io.Reader, b net.Conn, fromB io.Reader) {
	done := make(chan bool, 2)
	one := func(to net.Conn, from io.Reader) {
		_, err := io.Copy(to, from)
		if h, ok := to.(interface{ CloseWrite() error }); ok && err == nil {
			err = h.CloseWrite()
		}
		done <- err == nil
	}
	go one(a, fromB)
	go one(b, fromA)
	if <-done {
		<-done
	}
}
