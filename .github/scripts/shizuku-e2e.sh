#!/usr/bin/env bash
# Relay under a VPN: alone, with the LAN helper (ADR-0013), and
# over a USB cable (ADR-0014).
#
# Everything is the real thing: Shizuku's own server, started by adb as the
# shell's UID the way a person starts it; a VpnService that takes every route;
# Android's lockdown; and a PC that probes, pairs, handshakes and sends a packet
# that has to go out through the VPN and come back. Without the helper the PC
# must fail, or this proves nothing.
#
# Usage: shizuku-e2e.sh <output-directory>   (after both APKs are installed)
set -uo pipefail

OUT="${1:?usage: shizuku-e2e.sh <output-directory>}"
PKG=io.relay.app
VPN="${PKG}.test"
LAB=/data/local/tmp/vpnlab
EVIDENCE=files/e2e
WORK="$(mktemp -d)"
FAILED=0
mkdir -p "$OUT"
exec > >(tee "${OUT}/shizuku-e2e.log") 2>&1

fail() { echo "::error::$*"; FAILED=1; }
root() { adb shell su 0 "$@"; }
vpn() { adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a "$@" | tr -d '\r' | grep 'Broadcast completed'; }
must() {
  local want="$1" got; shift
  got="$(vpn "$@")"
  [[ "$got" == *"data=\"${want}\""* ]] || fail "The test VPN did not do '$*': $got"
}

# Pinned by hash: these run as the shell on the device under test.
fetch() {
  curl -fsSL --retry 3 -o "$2" "$1" && echo "$3  $2" | sha256sum -c - || { fail "could not fetch $1"; exit 1; }
}
fetch https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk \
  "${WORK}/shizuku.apk" 6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f &
fetch https://github.com/HmnDev-Tech/shevery/releases/download/15.0.r1190/shevery-v15.0.r1190-release.apk \
  "${WORK}/shevery.apk" 41bd41104bf8abc7eb7231ae1aa7eabceaf8b639a4eb1282dba526dd553f0060 &
dotnet build windows/Relay.E2E.Tests/Relay.E2E.Tests.csproj -c Release -v q > "${OUT}/cable-build.log" 2>&1 &
CABLE_BUILD=$!
( cd wg && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o "${WORK}/vpnlab" ./cmd/vpnlab ) || exit 1
wait "$CABLE_BUILD" || { cat "${OUT}/cable-build.log"; fail "the PC's half of the cable would not build"; }
wait
adb push "${WORK}/vpnlab" "$LAB" >/dev/null
adb shell chmod 755 "$LAB"

# Starts the server of $1 from the APK $2 the way "adb shell <path>" in its app says.
start_server() {
  local id="$1" dir
  adb shell pkill -f shizuku_server; adb shell pkill -f shevery_server
  adb install -r "$2" >/dev/null || { fail "$id would not install"; return 1; }
  # The permission a person gives in the app's dialog. The server reads it when it starts.
  adb shell pm grant "$PKG" moe.shizuku.manager.permission.API_V23
  dir="$(adb shell pm path "$id" | tr -d '\r' | sed -n 's/^package:\(.*\)\/base\.apk$/\1/p' | head -1)"
  adb shell "${dir}/lib/x86_64/libshizuku.so" | tail -4
  sleep 3
  adb shell ps -A -o USER,PID,NAME | tr -d '\r' | grep -iE '_server$' | grep -iE 'shizuku|shevery' \
    || fail "$id's server is not running"
}

# One session. $1 label, $2 whether the helper is on, $3 what the PC must end in,
# $4... the PC's command.
session() {
  local label="$1" helper="$2" want="$3" ready="" said="${WORK}/pc" runner; shift 3
  echo "=================== $label (helper: $helper)"
  adb shell run-as "$PKG" rm -f "${EVIDENCE}/ready" "${EVIDENCE}/host-done"
  vpn CLEAR >/dev/null
  adb shell am instrument -w -e class io.relay.app.e2e.LanHelperSessionTest -e helper "$helper" \
    "${VPN}/androidx.test.runner.AndroidJUnitRunner" > "${WORK}/device" 2>&1 &
  runner=$!
  for _ in $(seq 1 60); do
    ready="$(adb exec-out run-as "$PKG" cat "${EVIDENCE}/ready" 2>/dev/null | tr -d '\r' | grep 'helper=')"
    [ -n "$ready" ] && break
    kill -0 "$runner" 2>/dev/null || break
    sleep 1
  done
  echo "the phone: ${ready:-never got ready}"
  # Its process dying mid-session, as when Shizuku is stopped. Relay looks every
  # two seconds, and the PC has to find its own ports back.
  if [ -n "${KILL_HELPER:-}" ]; then adb shell pkill -f "${PKG}:lan"; sleep 7; fi
  timeout "${LIMIT:-70}" "$@" > "$said" 2>&1
  tr -d '\r' < "$said" | sed 's/^/the PC: /'
  adb shell ps -A -o USER,PID,NAME | grep "${PKG}:lan" | sed 's/^/helper process: /'
  adb shell run-as "$PKG" touch "${EVIDENCE}/host-done"
  wait "$runner"
  grep -q '^OK (' "${WORK}/device" || { cat "${WORK}/device"; fail "$label: the phone's half did not pass"; }
  grep -q "$want" "$said" || fail "$label: the PC should have ended in '$want'"
  if [ "$want" = "ANSWERED THROUGH THE VPN" ]; then
    vpn SEEN | grep -q '>203\.0\.113\.7:7007 ' || fail "$label: what the PC sent did not enter the VPN"
    [ "$helper" = false ] || grep -q '^beacon: .*"port":51822' "$said" || fail "$label: the helper did not answer the PC's probe"
  fi
  # daemon(false): it must not outlive the session it served.
  sleep 1
  if adb shell ps -A -o NAME | grep -q "${PKG}:lan"; then fail "$label: the helper is still running"; fi
}

OK="ANSWERED THROUGH THE VPN"

# The PC in one session with the phone: turned away on the network, then in over
# the cable, with the Windows app's own code on the real adb server.
from_cable() {
  "${WORK}/vpnlab" pc 127.0.0.1 | sed 's/^/network: /'
  RELAY_CABLE_PC="${WORK}/vpnlab" RELAY_CABLE_LOG="${WORK}/cable" \
    dotnet test windows/Relay.E2E.Tests/Relay.E2E.Tests.csproj -c Release --no-build \
    --filter Category=Cable --logger "console;verbosity=normal"
  sed 's/^/cable: /' "${WORK}/cable"
}
cable() {
  local label="$1, USB cable" case
  rm -f "${WORK}/cable"
  export -f from_cable; export WORK
  LIMIT=120 session "$label" false "$OK" bash -c from_cable
  grep -q '^network: NOT PAIRED' "${WORK}/pc" || fail "$label: the network should not have let the PC in"
  # By name: a filter that matches nothing is also a pass.
  for case in ThePcGetsInOverTheCableAndLeavesNoForwardBehind WithTheCableOutThePhoneServesNobodyOnLoopback; do
    grep -q "Passed Relay.E2E.Tests.CableTests.${case}" "${WORK}/pc" || fail "$label: ${case} did not pass"
  done
}

# The link the host can reach, as in vpn-reply-path.sh.
adb shell svc wifi disable
for _ in $(seq 1 20); do
  adb shell ip route get 10.0.2.2 2>/dev/null | grep -q '10\.0\.2\.15' && break
  sleep 1
done
# These are inside the range the host hands out to any socket that asks, and a port
# somebody holds is a redirect the emulator refuses. That read as "NO HANDSHAKE".
sudo sysctl -qw net.ipv4.ip_local_reserved_ports=47654,47655,51820,51822
redirect() {
  local reply
  for _ in $(seq 1 10); do
    reply="$(adb emu redir add "$1:${1#*:}" 2>&1 | tr -d '\r')"
    grep -q '^OK' <<< "$reply" && return
    echo "no redirect for $1: $(tr '\n' ' ' <<< "$reply")"
    sleep 2
  done
  ss -anup | grep ":${1#*:} "
  fail "the emulator would not redirect $1; nothing below would mean anything"
  exit 1
}
for forward in udp:47654 tcp:47655 udp:51820 udp:51822; do redirect "$forward"; done
adb shell appops set "$VPN" ACTIVATE_VPN allow

# A second link that is Android's own, as a tethered one is: an address the
# phone gave itself, in the "local" network, with the PC in a namespace beyond it.
TETHER=""
tether() {
  root ip link add usb9 type veth peer name pc9 || return 1
  adb shell "su 0 unshare -n sleep 900 </dev/null >/dev/null 2>&1 &"
  sleep 1
  TETHER="$(root ps -A -o PID,ARGS | tr -d '\r' | awk '$2 == "sleep" && $3 == 900 {print $1; exit}')"
  echo "the PC beyond the tether is process ${TETHER:-?}"
  [ -n "$TETHER" ] || return 1
  root ip link set pc9 netns "$TETHER" &&
    root nsenter "--net=/proc/${TETHER}/ns/net" ip addr add 192.168.77.2/24 dev pc9 &&
    root nsenter "--net=/proc/${TETHER}/ns/net" ip link set pc9 up &&
    root ip link set usb9 up &&
    root ip addr add 192.168.77.1/24 brd 192.168.77.255 dev usb9 &&
    root ndc network interface add local usb9 &&
    root ndc network route add local usb9 192.168.77.0/24
}
untether() { root ip link del usb9; [ -n "$TETHER" ] && root kill "$TETHER"; }
from_tether() { adb shell su 0 nsenter "--net=/proc/${TETHER}/ns/net" "$LAB" pc 192.168.77.1; }

echo "::group::Shizuku"
start_server moe.shizuku.privileged.api "${WORK}/shizuku.apk"
session "no VPN" false "NOTHING CAME BACK" "${WORK}/vpnlab" pc 127.0.0.1
KILL_HELPER=1 session "no VPN, helper killed" true "NOTHING CAME BACK" "${WORK}/vpnlab" pc 127.0.0.1
grep -q 'at port 51820' "${WORK}/pc" || fail "Relay did not take its ports back from a dead helper"
# These two VPNs let the PC's packets in, and would take the UDP answers: the
# probe's and the tunnel's. Relay names the interface they came in on.
for shape in halves bypass; do
  must up UP --es shape "$shape"; sleep 2
  session "$shape" false "$OK" "${WORK}/vpnlab" pc 127.0.0.1
  grep -q '^beacon: {' "${WORK}/pc" || fail "$shape: the PC's probe went unanswered"
  must down DOWN; sleep 1
done
must up UP --es shape full; sleep 2
session "full tunnel" false "NOT PAIRED" "${WORK}/vpnlab" pc 127.0.0.1
session "full tunnel" true "$OK" "${WORK}/vpnlab" pc 127.0.0.1
cable "full tunnel"
must down DOWN
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
must lockdown LOCKDOWN; sleep 3
session "lockdown" false "NOT PAIRED" "${WORK}/vpnlab" pc 127.0.0.1
session "lockdown" true "$OK" "${WORK}/vpnlab" pc 127.0.0.1
cable "lockdown"
echo "::endgroup::"

echo "::group::A tethered link, under the same lockdown"
if tether; then
  adb shell ip rule | tr -d '\r'
  export -f from_tether; export TETHER LAB
  session "tethered, lockdown" false "NOT PAIRED" bash -c from_tether
  session "tethered, lockdown" true "$OK" bash -c from_tether
else
  fail "could not build the tethered link"
fi
untether
echo "::endgroup::"

echo "::group::Shevery"
unzip -p "${WORK}/shevery.apk" assets/shevery-stub.apk > "${WORK}/stub.apk"
adb shell pkill -f shizuku_server
adb uninstall moe.shizuku.privileged.api >/dev/null
# Shevery's own compatibility stub; it is what defines the permission here.
adb install "${WORK}/stub.apk" >/dev/null || fail "Shevery's stub would not install"
start_server com.hamondev.shevery "${WORK}/shevery.apk"
session "lockdown, Shevery" true "$OK" "${WORK}/vpnlab" pc 127.0.0.1
echo "::endgroup::"

# Leave the device as the tests after this one expect it.
adb logcat -d -s RelayLanHelper RelayShizuku ShizukuServer ShizukuServiceStarter UserServiceManager > "${OUT}/shizuku-logcat.txt" 2>/dev/null
must down DOWN
must unlocked UNLOCK
adb shell pkill -f shevery_server; adb shell pkill -f shizuku_server
adb uninstall com.hamondev.shevery >/dev/null; adb uninstall moe.shizuku.privileged.api >/dev/null
for forward in udp:47654 tcp:47655 udp:51820 udp:51822; do adb emu redir del "$forward" >/dev/null; done
adb shell svc wifi enable
for _ in $(seq 1 20); do
  adb shell ip -4 -o addr show wlan0 2>/dev/null | grep -q inet && break
  sleep 1
done
exit "$FAILED"
