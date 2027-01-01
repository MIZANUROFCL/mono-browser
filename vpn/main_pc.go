//go:build pc

package main

import (
	"bufio"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net"
	"os"
)

// ours cannot be told on a computer; there the token does it.
func ours(net.Conn) bool { return false }

// For computers this is a program of its own, which the browser starts. What to connect to comes in through standard
// input, as anyone on the computer can read a program's arguments. It ends when the browser does.
func main() {
	if len(os.Args) > 1 && os.Args[1] == "hello" {
		fmt.Println(hello(os.Args[2:]))
		return
	}
	in := bufio.NewReader(os.Stdin)
	line, err := in.ReadBytes('\n')
	var c struct {
		Conf, Addresses, DNS string
		MTU                  int
	}
	if err != nil || json.Unmarshal(line, &c) != nil {
		os.Exit(2)
	}
	word := make([]byte, 24)
	rand.Read(word)
	token := hex.EncodeToString(word)
	t, err := startFor(token, c.Conf, c.Addresses, c.DNS, c.MTU)
	if err != nil {
		// Not the reason itself: it can hold a part of the file.
		fmt.Println("{\"error\":true}")
		os.Exit(1)
	}
	fmt.Printf("{\"port\":%d,\"token\":%q}\n", t.port(), token)
	for {
		l, err := in.ReadString('\n')
		if err != nil {
			t.stop()
			return
		}
		switch l {
		case "heard\n":
			fmt.Printf("{\"heard\":%s}\n", t.handshake())
		case "moved\n":
			t.moved()
		}
	}
}
