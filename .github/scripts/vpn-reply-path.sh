#!/usr/bin/env bash
# What a VPN app does to Relay's answers, measured on a real Android image.
#
# A real VpnService (in the test APK) captures Relay. A listener running as
# Relay's own UID answers the host, which plays the PC, over each kind of socket
# Relay answers on. Every probe ends in one of three ways:
#
#   dropped    the PC's packet never reached the listener
#   swallowed  it arrived, and the answer went into the VPN
#   answered   the PC got the answer, and none of it entered the VPN
#
# docs/vpn-compat.md ("What Android does with a PC's packet") rests on this, so
# a platform that behaves differently fails here rather than going unnoticed.
#
# Usage: vpn-reply-path.sh <output-directory>   (after both APKs are installed)
set -uo pipefail

OUT="${1:?usage: vpn-reply-path.sh <output-directory>}"
PKG=io.relay.app
VPN="${PKG}.test"
LAB=/data/local/tmp/vpnlab
WORK="$(mktemp -d)"
mkdir -p "$OUT"
FAILED=0
exec > >(tee "${OUT}/vpn-reply-path.log") 2>&1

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
  local mode="${1#shell:}" port="$2" as="run-as $PKG ./vpnlab" kind reply
  kind="${mode%%-*}"
  [ "$1" = "$mode" ] || as="$LAB"
  # Without the redirect nothing is sent, which reads as "dropped".
  for _ in 1 2 3; do
    reply="$(adb emu redir add "${kind}:${port}:${port}" 2>&1 | tr -d '\r')"
    grep -q '^OK' <<< "$reply" && break
    echo "$1 on ${port}: no redirect: $(tr '\n' ' ' <<< "$reply")"
    sleep 1
  done
  # Nothing is asked until the listener is up: one that did not start measured
  # nothing, so it is started again, and what stopped it is in the log.
  for _ in 1 2 3; do
    : > "${WORK}/${port}.host"
    # shellcheck disable=SC2086
    timeout 9 adb shell $as listen "$port" "$mode" "$IFACE" "$INDEX" > "${WORK}/${port}.device" 2>&1 &
    for _ in $(seq 1 25); do
      grep -q '^listening' "${WORK}/${port}.device" && break
      sleep 0.2
    done
    if grep -q '^listening' "${WORK}/${port}.device"; then
      "${WORK}/vpnlab" ask "$kind" "127.0.0.1:${port}" > "${WORK}/${port}.host" 2>&1
      wait
      return
    fi
    wait
    echo "$1 on ${port}: the listener did not start: $(tr -d '\r' < "${WORK}/${port}.device" | tr '\n' ' ')"
  done
}

MODES="udp-plain udp-bindtodevice udp-unicastif udp-pktinfo tcp-plain tcp-bindtodevice shell:udp-plain shell:udp-pktinfo shell:tcp-plain"

# What each probe must end in. $1 round, $2 mode, $3 what setsockopt said.
expected() {
  case "$1:$2" in
    none:*) echo answered ;;
    without-lan:shell:* | exclude-lan:shell:*) echo answered ;;
    # The two controls, for a VPN that takes the LAN. The same link delivers to another app at the same
    # moment, so "dropped" below is about Relay's UID and not a dead link.
    *:shell:udp-plain) echo swallowed ;;
    *:shell:udp-pktinfo) echo answered ;;
    # What the Shizuku helper's pairing port rests on (ADR-0013).
    *:shell:tcp-plain) echo answered ;;
    # A default route, or lockdown: Android drops what arrives for the apps
    # inside. There is nothing to answer, whatever the socket.
    full:* | lockdown:*) echo dropped ;;
    # The LAN is not the VPN's at all. This is "allow local network access".
    without-lan:* | exclude-lan:*) echo answered ;;
    # Not isolated: it arrives, and only a UDP answer goes the wrong way.
    *:udp-plain) echo swallowed ;;
    # Refused to an ordinary app before Linux 5.7; the socket is then a plain one.
    *:udp-bindtodevice) if [ "$3" = "<nil>" ]; then echo answered; else echo swallowed; fi ;;
    *) echo answered ;;
  esac
}

round() {
  echo "=================== $1"
  snapshot
  vpn CLEAR >/dev/null
  local port="$2" mode pids=() seen device arrived invpn option host verdict want
  for mode in $MODES; do probe "$mode" "$port" & pids+=($!); port=$((port + 1)); done
  # And the other direction: an ordinary socket of Relay's, dialling out the
  # way it does for the PC's traffic. That has to use the VPN.
  adb shell run-as "$PKG" ./vpnlab ask udp "203.0.113.7:$2" >/dev/null 2>&1 & pids+=($!)
  wait "${pids[@]}"
  seen="$(vpn SEEN)"
  port="$2"
  for mode in $MODES; do
    device="$(tr -d '\r' < "${WORK}/${port}.device")"
    arrived="$(grep -cE '^(got one|accepted)' <<< "$device")"
    invpn="$(grep -cE "[0-9.]+:${port}>" <<< "$seen")"
    option="$(sed -n 's/^setsockopt: //p' <<< "$device" | head -1)"
    host="$(cat "${WORK}/${port}.host")"
    verdict="unclear"
    if ! grep -q '^listening' <<< "$device"; then verdict="the listener never started"
    elif [[ "$host" == REPLY:* ]] && [ "$invpn" -eq 0 ]; then verdict=answered
    elif [[ "$host" == REPLY:* ]]; then verdict="answered, and in the VPN too"
    elif [ "$arrived" -eq 0 ]; then verdict=dropped
    elif [ "$invpn" -gt 0 ]; then verdict=swallowed
    fi
    want="$(expected "$1" "$mode" "$option")"
    printf '[%s] %-20s %-10s %s\n' "$1" "$mode" "$verdict" "${option:+(setsockopt: $option)}"
    if [ "$verdict" != "$want" ]; then
      echo "::error::VPN '$1', $mode: expected $want, got $verdict"
      echo "  the PC's side: $(tr '\n' ' ' <<< "$host")"
      echo "  the phone's side: $(tr '\n' ' ' <<< "$device")"
      FAILED=1
    fi
    port=$((port + 1))
  done
  # And what Relay itself says about this VPN, which its screen and the PC go by.
  case "$1" in full | lockdown) want=true ;; *) want=false ;; esac
  if adb shell am instrument -w -e class io.relay.app.e2e.VpnIsolationTest -e isolated "$want" \
      "${VPN}/androidx.test.runner.AndroidJUnitRunner" > "${WORK}/says" 2>&1 && grep -q '^OK (1 test)' "${WORK}/says"; then
    echo "[$1] Relay says isolated=${want}, as measured"
  else
    echo "::error::VPN '$1': Relay should have said isolated=${want}"
    cat "${WORK}/says"
    FAILED=1
  fi
  if [ "$1" != none ]; then
    if grep -q ">203\.0\.113\.7:$2 " <<< "$seen"; then
      echo "[$1] what Relay sends out  entered the VPN"
    else
      echo "::error::VPN '$1': what Relay sends out did not enter the VPN"
      FAILED=1
    fi
  fi
}

# A step that did not happen would leave the next round measuring something else.
must() {
  local want="$1" got; shift
  got="$(vpn "$@")"
  echo "VPN $*: $got"
  [[ "$got" == *"data=\"${want}\""* ]] || { echo "::error::The test VPN did not do '$*'"; FAILED=1; }
}

adb shell appops set "$VPN" ACTIVATE_VPN allow
# Below 32768: above it, any outgoing connection may already hold the port.
round none 22000
port=22010
shapes="full halves bypass open-ipv6 without-lan"
# VpnService.Builder.excludeRoute is new in Android 13.
[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" -ge 33 ] && shapes="$shapes exclude-lan"
for shape in $shapes; do
  must up UP --es shape "$shape"; sleep 2
  round "$shape" "$port"; port=$((port + 10))
  must down DOWN; sleep 1
done
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
must lockdown LOCKDOWN; sleep 3
round lockdown "$port"
must down DOWN
must unlocked UNLOCK
must disowned DISOWN

# Leave the device as the tests after this one expect it.
adb shell svc wifi enable
for _ in $(seq 1 20); do
  adb shell ip -4 -o addr show wlan0 2>/dev/null | grep -q inet && break
  sleep 1
done
exit "$FAILED"