//go:build pc

package main

import (
	"fmt"
	"runtime"
	"strconv"
	"syscall"
	"time"
	"unsafe"
)

// Windows Hello, through the parts of Windows which offer it. There is no library for it here: these are calls by the
// place of a function in its table, as the headers of Windows give them.
var (
	combase     = syscall.NewLazyDLL("combase.dll")
	roInit      = combase.NewProc("RoInitialize")
	roFactory   = combase.NewProc("RoGetActivationFactory")
	stringNew   = combase.NewProc("WindowsCreateString")
	verifier    = "Windows.Security.Credentials.UI.UserConsentVerifier"
	idStatics   = syscall.GUID{Data1: 0xaf4f3f91, Data2: 0x564c, Data3: 0x4ddc, Data4: [8]byte{0xb8, 0xb5, 0x97, 0x34, 0x47, 0x62, 0x7c, 0x65}}
	idInterop   = syscall.GUID{Data1: 0x39e050c3, Data2: 0x4e74, Data3: 0x441a, Data4: [8]byte{0x8d, 0xc0, 0xb8, 0x11, 0x04, 0xdf, 0x94, 0x9c}}
	idResult    = syscall.GUID{Data1: 0xfd596ffd, Data2: 0x2318, Data3: 0x558f, Data4: [8]byte{0x9d, 0xbe, 0xd2, 0x1d, 0xf4, 0x37, 0x64, 0xa5}}
	idAsyncInfo = syscall.GUID{Data1: 0x00000036, Data4: [8]byte{0xc0, 0, 0, 0, 0, 0, 0, 0x46}}
)

// object is anything Windows hands out: its first word leads to the table of its functions.
type object struct{ table *[16]uintptr }

// The addresses given have to stay where they are until it is done.
//
//go:uintptrescapes
func (o *object) call(n int, args ...uintptr) bool {
	r, _, _ := syscall.SyscallN(o.table[n], append([]uintptr{uintptr(unsafe.Pointer(o))}, args...)...)
	return int32(r) >= 0
}

func words(s string) uintptr {
	u, err := syscall.UTF16FromString(s)
	if err != nil {
		return 0
	}
	var h uintptr
	stringNew.Call(uintptr(unsafe.Pointer(&u[0])), uintptr(len(u)-1), uintptr(unsafe.Pointer(&h)))
	return h
}

func factory(id *syscall.GUID) *object {
	var o *object
	r, _, _ := roFactory.Call(words(verifier), uintptr(unsafe.Pointer(id)), uintptr(unsafe.Pointer(&o)))
	if int32(r) < 0 {
		return nil
	}
	return o
}

// outcome waits for an answer, for as long as the user needs. -1 if there is none.
func outcome(op *object) int32 {
	var info *object
	if op == nil || !op.call(0, uintptr(unsafe.Pointer(&idAsyncInfo)), uintptr(unsafe.Pointer(&info))) {
		return -1
	}
	for end := time.Now().Add(3 * time.Minute); time.Now().Before(end); time.Sleep(40 * time.Millisecond) {
		var status int32
		if !info.call(7, uintptr(unsafe.Pointer(&status))) || status > 1 {
			return -1
		}
		if status == 1 {
			var v int32 = -1
			if !op.call(8, uintptr(unsafe.Pointer(&v))) {
				return -1
			}
			return v
		}
	}
	return -1
}

// hello says "yes", "no", or "none" if this computer cannot ask; after that the number Windows gave.
func hello(args []string) string {
	runtime.LockOSThread()
	if combase.Load() != nil || roInit.Find() != nil {
		return "none"
	}
	roInit.Call(1)
	statics := factory(&idStatics)
	if statics == nil {
		return "none"
	}
	var op *object
	if len(args) == 1 && args[0] == "able" {
		n := int32(-1)
		if statics.call(6, uintptr(unsafe.Pointer(&op))) {
			n = outcome(op)
		}
		if n == 0 {
			return "yes 0"
		}
		return fmt.Sprint("none ", n)
	}
	if len(args) != 2 || args[0] != "ask" {
		return "none"
	}
	why := words("Mono wants to show your passwords")
	window, _ := strconv.ParseUint(args[1], 10, 64)
	own := true
	if f := factory(&idInterop); f == nil || window == 0 || !f.call(6, uintptr(window), why, uintptr(unsafe.Pointer(&idResult)), uintptr(unsafe.Pointer(&op))) {
		op, own = nil, false
		if !statics.call(7, why, uintptr(unsafe.Pointer(&op))) {
			return "none"
		}
	}
	n := outcome(op)
	word := "no"
	switch n {
	case 0:
		word = "yes"
	case 1, 2, 3, -1:
		word = "none"
	}
	return fmt.Sprint(word, " ", n, " ", own)
}
