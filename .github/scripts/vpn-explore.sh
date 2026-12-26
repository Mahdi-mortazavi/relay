#!/usr/bin/env bash
# Measures, on a real Android image, which way a reply leaves when a VPN app
# full-tunnels Relay: every socket kind Relay answers on, each mechanism that
# might get it out, with the VPN off, on, and in lockdown. Prints; judges
# nothing.
#
# Usage: vpn-explore.sh <output-directory>   (after both APKs are installed)
set -uo pipefail

OUT="${1:?usage: vpn-explore.sh <output-directory>}"
PKG=io.relay.app
VPN="${PKG}.test"
LAB=/data/local/tmp/vpnlab
WORK="$(mktemp -d)"
mkdir -p "$OUT"
exec > >(tee "${OUT}/vpn-explore.log") 2>&1

vpn() { adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a "$1" | tr -d '\r' | grep 'Broadcast completed'; }

( cd wg && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o "${WORK}/vpnlab" ./cmd/vpnlab ) || exit 1
adb push "${WORK}/vpnlab" "$LAB" >/dev/null
adb shell chmod 755 "$LAB"
adb shell run-as "$PKG" cp "$LAB" ./vpnlab
adb shell run-as "$PKG" chmod 700 ./vpnlab

echo "== device"
adb shell uname -r
adb shell cat /proc/sys/net/ipv4/tcp_fwmark_accept /proc/sys/net/ipv4/fwmark_reflect 2>&1
UID_APP="$(adb shell run-as "$PKG" id -u | tr -d '\r')"
echo "Relay's uid: ${UID_APP}"
adb shell ip -4 -o addr
IFACE="$(adb shell ip -4 -o addr | tr -d '\r' | awk '$4 ~ /^10\.0\.2\.15\// {print $2; exit}')"
echo "the redirected interface: ${IFACE:-none}"

snapshot() {
  echo "-- rules"; adb shell ip rule
  echo "-- route to the PC for Relay, plain / through ${IFACE}"
  adb shell ip route get 10.0.2.2 uid "$UID_APP"
  adb shell ip route get 10.0.2.2 oif "$IFACE" uid "$UID_APP"
}

# One probe. Each has its own port, so a round runs them all at once and the
# VPN's list is told apart by port.
probe() {
  local mode="$1" port="$2" kind="${1%%-*}"
  adb emu redir add "${kind}:${port}:${port}" >/dev/null
  timeout 9 adb shell run-as "$PKG" ./vpnlab listen "$port" "$mode" "$IFACE" > "${WORK}/${port}.device" 2>&1 &
  sleep 2
  "${WORK}/vpnlab" ask "$kind" "127.0.0.1:${port}" > "${WORK}/${port}.host" 2>&1
  wait
}

MODES="udp-plain udp-bindtodevice udp-unicastif udp-pktinfo tcp-plain tcp-bindtodevice"
round() {
  echo "=================== $1"
  snapshot
  vpn CLEAR >/dev/null
  local port="$2" mode pids=() seen
  for mode in $MODES; do probe "$mode" "$port" & pids+=($!); port=$((port + 1)); done
  wait "${pids[@]}"
  seen="$(vpn SEEN)"
  port="$2"
  for mode in $MODES; do
    echo "[$1] ${mode}: host says $(cat "${WORK}/${port}.host")"
    tr -d '\r' < "${WORK}/${port}.device" | sed 's/^/      device: /'
    echo "      in the VPN: $(printf '%s' "$seen" | grep -o "[a-z]* [0-9.]*:${port}>[^;]*" | tr '\n' ' ')"
    port=$((port + 1))
  done
}
adb shell appops set "$VPN" ACTIVATE_VPN allow
round "no VPN" 42000
echo "VPN: $(vpn UP)"; sleep 3
round "VPN" 42010
echo "VPN: $(vpn DOWN)"; sleep 2
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
echo "VPN: $(vpn LOCKDOWN)"; sleep 4
echo "VPN: $(vpn SEEN)"
round "lockdown" 42020
echo "VPN: $(vpn DOWN)"; sleep 2
round "lockdown, VPN down" 42030
echo "VPN: $(vpn UNLOCK)"; sleep 2
round "after unlock" 42040