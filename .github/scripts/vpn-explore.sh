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

vpn() { adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a "$@" | tr -d '\r' | grep 'Broadcast completed'; }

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
# One link, live and default. With Wi-Fi up the redirected interface is mobile
# data in the background, and even a phone with no VPN answers by the other one.
adb shell svc wifi disable
for _ in $(seq 1 20); do
  adb shell ip route get 10.0.2.2 uid "$UID_APP" 2>/dev/null | grep -q '10\.0\.2\.15' && break
  sleep 1
done
read -r INDEX IFACE <<< "$(adb shell ip -4 -o addr | tr -d '\r' | awk '$4 ~ /^10\.0\.2\.15\// {sub(":","",$1); print $1, $2; exit}')"
echo "the only link: ${IFACE:-none} (${INDEX:-?})"

snapshot() {
  echo "-- route to the PC for Relay, plain / through ${IFACE}"
  adb shell ip route get 10.0.2.2 uid "$UID_APP"
  adb shell ip route get 10.0.2.2 oif "$IFACE" uid "$UID_APP"
  echo "-- what the platform's packet filter holds for Relay (${UID_APP}) and the shell (2000)"
  { adb shell dumpsys connectivity trafficcontroller; adb shell dumpsys netd trafficcontroller; } 2>/dev/null \
    | tr -d '\r' | grep -E "^ *(${UID_APP}|2000) .*(MATCH|iif)" | sort -u
}

# One probe. Each has its own port, so a round runs them all at once and the
# VPN's list is told apart by port. A mode starting with "shell:" runs as the
# shell's UID instead of Relay's: same socket, same moment, another app.
probe() {
  local mode="${1#shell:}" port="$2" as="run-as $PKG ./vpnlab" kind
  kind="${mode%%-*}"
  [ "$1" = "$mode" ] || as="$LAB"
  adb emu redir add "${kind}:${port}:${port}" >/dev/null
  # shellcheck disable=SC2086
  timeout 9 adb shell $as listen "$port" "$mode" "$IFACE" "$INDEX" > "${WORK}/${port}.device" 2>&1 &
  sleep 2
  "${WORK}/vpnlab" ask "$kind" "127.0.0.1:${port}" > "${WORK}/${port}.host" 2>&1
  wait
}

MODES="udp-plain udp-bindtodevice udp-unicastif udp-pktinfo tcp-plain tcp-bindtodevice shell:udp-plain shell:udp-pktinfo"
round() {
  echo "=================== $1"
  snapshot
  vpn CLEAR >/dev/null
  local port="$2" mode pids=() seen device
  for mode in $MODES; do probe "$mode" "$port" & pids+=($!); port=$((port + 1)); done
  wait "${pids[@]}"
  seen="$(vpn SEEN)"
  port="$2"
  for mode in $MODES; do
    device="$(tr -d '\r' < "${WORK}/${port}.device")"
    printf '[%s] %-20s arrived=%s in-vpn=%s setsockopt=%s host: %s\n' "$1" "$mode" \
      "$(grep -cE '^(got one|accepted)' <<< "$device")" \
      "$(grep -oE "[0-9.]+:${port}>[^;]*" <<< "$seen" | tr '\n' ',')" \
      "$(sed -n 's/^setsockopt: //p' <<< "$device" | head -1)" \
      "$(cut -c1-24 "${WORK}/${port}.host")"
    grep -E 'answered: [^<]|^listen:' <<< "$device" | head -1 | cut -c1-160
    port=$((port + 1))
  done
}

adb shell appops set "$VPN" ACTIVATE_VPN allow
round none 42000
port=42010
for shape in full halves bypass; do
  echo "VPN: $(vpn UP --es shape "$shape")"; sleep 2
  round "$shape" "$port"; port=$((port + 10))
  echo "VPN: $(vpn DOWN)"; sleep 1
done
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
echo "VPN: $(vpn LOCKDOWN)"; sleep 3
round lockdown "$port"
echo "VPN: $(vpn DOWN)"
echo "VPN: $(vpn UNLOCK)"
adb shell svc wifi enable