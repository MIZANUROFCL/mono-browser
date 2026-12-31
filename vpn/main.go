//go:build !pc

package main

/*
#include <stdlib.h>
*/
import "C"

import "sync"

var (
	mu  sync.Mutex
	now *tunnel
)

// monoStart gives the proxy's port, or -1.
//
//export monoStart
func monoStart(conf, addresses, dns *C.char, mtu C.int) C.int {
	mu.Lock()
	defer mu.Unlock()
	if now != nil {
		now.stop()
		now = nil
	}
	t, err := start(C.GoString(conf), C.GoString(addresses), C.GoString(dns), int(mtu))
	if err != nil {
		return -1
	}
	now = t
	return C.int(t.port())
}

//export monoStop
func monoStop() {
	mu.Lock()
	defer mu.Unlock()
	if now != nil {
		now.stop()
		now = nil
	}
}

//export monoHeard
func monoHeard() C.int {
	mu.Lock()
	defer mu.Unlock()
	if now != nil && now.handshake() != "0" {
		return 1
	}
	return 0
}

//export monoMoved
func monoMoved() {
	mu.Lock()
	defer mu.Unlock()
	if now != nil {
		now.moved()
	}
}

func main() {}
