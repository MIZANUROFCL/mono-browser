#!/bin/sh
# Builds the VPN library from vpn/ into app/src/main/jniLibs. Needs Go and the Android NDK.
#   NDK=/path/to/android-ndk tools/vpn.sh [output folder] [abis…]
set -e
cd "$(dirname "$0")/../vpn"
out=${1:-../app/src/main/jniLibs}
[ $# -gt 0 ] && shift
[ $# -gt 0 ] || set -- arm64-v8a armeabi-v7a
for abi in "$@"; do
	case $abi in
		arm64-v8a) arch=arm64 cc=aarch64-linux-android24 ;;
		armeabi-v7a) arch=arm cc=armv7a-linux-androideabi24 ;;
		x86_64) arch=amd64 cc=x86_64-linux-android24 ;;
	esac
	mkdir -p "$out/$abi"
	CGO_ENABLED=1 GOOS=android GOARCH=$arch GOARM=7 CC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/$cc-clang" \
		CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,-soname,libmonovpn.so" \
		go build -buildmode=c-shared -trimpath -buildvcs=false -ldflags="-s -w -buildid=" -o "$out/$abi/libmonovpn.so" .
	rm -f "$out/$abi/libmonovpn.h"
done
