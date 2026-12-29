#!/usr/bin/env bash
# Relay's own helper, started over the cable (ADR-0017), with no Shizuku on the phone.
#
# The Windows app's own code asks and starts it through the real adb server, the
# person's answer comes from the test on the phone, and then a PC on the network has
# to get through a full-tunnel VPN and through lockdown. After that: the cable gone,
# the helper killed, the VPN gone, another app that tries to use it, Relay turned off,
# force-stopped and updated.
#
# Usage: own-helper-e2e.sh <output-directory>   (after both APKs are installed)
set -uo pipefail

OUT="${1:?usage: own-helper-e2e.sh <output-directory>}"
LOG=own-helper-e2e.log
. "$(dirname "$0")/vpn-lab.sh"

# Written so that the shell that looks for it does not find itself.
STARTER='[r]elay-helper-starter'
OK="ANSWERED THROUGH THE VPN"
build_the_pc

# The certificate of this build: the PC must not accept another, and by default accepts only a release.
APK="$(find android/app/build/outputs/apk/debug -name '*x86_64*.apk' | head -1)"
RELAY_CABLE_CERT="$("$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/apksigner" verify --print-certs "$APK" \
  | sed -n 's/.*certificate SHA-256 digest: //p' | head -1)"
[ -n "$RELAY_CABLE_CERT" ] || fail "no certificate could be read from ${APK:-no APK}"
export RELAY_CABLE_CERT WORK VPN

starter() { adb shell "pgrep -f '$STARTER'" | tr -d '\r' | head -1; }
# $1 seconds to wait, $2 what it means when it is still there.
starter_ends() {
  for _ in $(seq 1 "$1"); do [ -z "$(starter)" ] && return; sleep 1; done
  fail "$2"
}
# One instrumented test that needs the starter and no PC.
on_the_phone() {
  adb shell am instrument -w -e class "io.relay.app.e2e.OwnHelperTest#$1" \
    "${VPN}/androidx.test.runner.AndroidJUnitRunner" > "${WORK}/one" 2>&1
  grep -q '^OK (' "${WORK}/one" || { cat "${WORK}/one"; fail "$1 did not pass"; }
}
from_cable() {
  "${WORK}/vpnlab" pc 127.0.0.1 | sed 's/^/before: /'
  dotnet test windows/Relay.E2E.Tests/Relay.E2E.Tests.csproj -c Release --no-build \
    --filter Category=Helper --logger "console;verbosity=normal"
  sleep 2
  "${WORK}/vpnlab" pc 127.0.0.1
}
vpn_goes() {
  adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a DOWN | tail -1
  # Half a minute is what a VPN that reconnects is given.
  for _ in $(seq 1 50); do
    adb shell ps -A -o NAME | grep -q 'io.relay.app:helper' || { echo "the helper left"; break; }
    sleep 1
  done
  sleep 2
  "${WORK}/vpnlab" pc 127.0.0.1
}
vpn_comes() { adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a UP --es shape full | tail -1; }
export -f from_cable vpn_goes vpn_comes

open_the_link
[ -z "$(starter)" ] || fail "a starter is there before anybody asked for one"
must up UP --es shape full; sleep 2

echo "::group::Started over the cable, allowed once"
LIMIT=170 session "cable, asked" own-ask "$OK" bash -c from_cable
grep -q '^before: NOT PAIRED' "${WORK}/pc" || fail "the network should not have let the PC in before the helper"
for case in APhoneWhoseRelayIsNotAReleaseIsNotAsked ThePhoneStartsRelaysHelperOnceThePersonAllowsIt; do
  grep -q "Passed Relay.E2E.Tests.HelperTests.${case}" "${WORK}/pc" || fail "${case} did not pass"
done
[ -n "$(starter)" ] || fail "the starter did not outlive the session"
adb shell ps -A -o USER,PID,PPID,ARGS | tr -d '\r' | grep -E "$STARTER|app_process|47656" | grep -v grep
echo "::endgroup::"

echo "::group::Without the cable"
# What pulling it does to adb: every connection to the phone goes, with what hung on it.
adb kill-server; adb start-server; timeout 60 adb wait-for-device
[ -n "$(starter)" ] || fail "the starter went with the cable"
session "cable out" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
KILL_HELPER=1 KILL_WAIT=15 session "cable out, helper killed" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
session "turned off by the person" own-denied "NOT PAIRED" "${WORK}/vpnlab" pc 127.0.0.1
LIMIT=100 session "the VPN goes" own-allowed "NOTHING CAME BACK" bash -c vpn_goes
grep -q '^the helper left' "${WORK}/pc" || fail "the helper stayed with no VPN around Relay"
grep -q 'at port 51820' "${WORK}/pc" || fail "Relay did not take its ports back"
LIMIT=110 session "the VPN comes under a connected PC" own-later "$OK" "${WORK}/vpnlab" follow 127.0.0.1 bash -c vpn_comes
grep -q '^the phone moved to port 51822' "${WORK}/pc" || fail "the connected PC was not led to the helper"
must down DOWN; sleep 2
# With no helper to go over to, the phone says so within seconds instead of after three minutes.
LIMIT=110 session "the VPN comes, and there is no helper" own-cut "NOTHING CAME BACK" "${WORK}/vpnlab" follow 127.0.0.1 bash -c vpn_comes
echo "::endgroup::"

echo "::group::Lockdown"
# Lockdown over a tunnel that is up makes Android connect the VPN again on the same tun0.
# netd can refuse that ("already assigned to netId"), and then nothing enters the VPN.
# So it goes down first, and Android starts it itself, as in shizuku-e2e.sh.
must down DOWN; sleep 2
adb shell dpm set-device-owner "${VPN}/io.relay.app.testvpn.TestVpnAdmin"
must lockdown LOCKDOWN; sleep 3
session "lockdown" own-denied "NOT PAIRED" "${WORK}/vpnlab" pc 127.0.0.1
session "lockdown" own-allowed "$OK" "${WORK}/vpnlab" pc 127.0.0.1
echo "::endgroup::"

echo "::group::Another app"
on_the_phone anotherAppCannotUseTheHelper
# It can touch the port. The helper then finds that nobody called it, and ends.
adb shell am start -n "${PKG}/.MainActivity" >/dev/null; sleep 3
adb logcat -c
must refused ASK_HELPER
must touched TOUCH_STARTER
sleep 8
adb logcat -d -s RelayLanHelper | grep -q 'Relay did not call' || fail "the helper did not run, so this proved nothing"
adb logcat -d -s RelayLanHelper | grep -q 'standing on' && fail "a helper that Relay did not call stood on the network"
adb shell ps -A -o NAME | grep -q "${PKG}:helper" && fail "a helper that Relay did not call stayed"
[ -n "$(starter)" ] || fail "another app could end the starter"
# And a Relay that was force-stopped stays stopped.
adb shell am force-stop "$PKG"
must touched TOUCH_STARTER; sleep 5
[ -z "$(adb shell pidof "$PKG" | tr -d '\r')" ] || fail "touching the port started Relay again"
echo "::endgroup::"

echo "::group::How it ends"
on_the_phone turningItOffTellsTheStarter
starter_ends 10 "the starter stayed after the person turned the helper off"

start() {
  local apk; apk="$(adb shell pm path "$PKG" | tr -d '\r' | sed 's/^package://')"
  adb exec-out "CLASSPATH=${apk} app_process /system/bin io.relay.app.net.lan.HelperMain start"
  sleep 1
  [ -n "$(starter)" ] || fail "the starter did not start"
}
start; start
[ "$(adb shell "pgrep -f '$STARTER'" | wc -l)" = 1 ] || fail "starting it twice left two"
# Not a verdict: what Android does to it when USB debugging is turned off and on.
root setprop ctl.restart adbd; sleep 3; timeout 60 adb wait-for-device
echo "after adbd was restarted: the starter is $([ -n "$(starter)" ] && echo there || echo gone)"
[ -n "$(starter)" ] || start
adb install -r "$APK" >/dev/null || fail "Relay would not update"
starter_ends 75 "the starter outlived the Relay it came from"
echo "::endgroup::"

adb logcat -d -s RelayLanHelper RelayOwnHelper RelayLanSession > "${OUT}/own-helper-logcat.txt" 2>/dev/null
must down DOWN
must unlocked UNLOCK
close_the_link
exit "$FAILED"
