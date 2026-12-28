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
LOG=shizuku-e2e.log
. "$(dirname "$0")/vpn-lab.sh"

# Pinned by hash: these run as the shell on the device under test.
fetch() {
  curl -fsSL --retry 3 -o "$2" "$1" && echo "$3  $2" | sha256sum -c - || { fail "could not fetch $1"; exit 1; }
}
fetch https://github.com/RikkaApps/Shizuku/releases/download/v13.6.0/shizuku-v13.6.0.r1086.2650830c-release.apk \
  "${WORK}/shizuku.apk" 6e273ab0e991c4e79bc8b1bbb9b9dd739ccac1a8712a541a214078886b7b790f &
fetch https://github.com/HmnDev-Tech/shevery/releases/download/15.0.r1190/shevery-v15.0.r1190-release.apk \
  "${WORK}/shevery.apk" 41bd41104bf8abc7eb7231ae1aa7eabceaf8b639a4eb1282dba526dd553f0060 &
build_the_pc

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

open_the_link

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
must disowned DISOWN
adb shell pkill -f shevery_server; adb shell pkill -f shizuku_server
adb uninstall com.hamondev.shevery >/dev/null; adb uninstall moe.shizuku.privileged.api >/dev/null
close_the_link
exit "$FAILED"
