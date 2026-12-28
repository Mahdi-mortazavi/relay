# Shared by the scripts that run a whole PC session with Relay under a VPN
# (shizuku-e2e.sh, own-helper-e2e.sh). Sourced, with OUT and LOG set.
PKG=io.relay.app
VPN="${PKG}.test"
LAB=/data/local/tmp/vpnlab
EVIDENCE=files/e2e
WORK="$(mktemp -d)"
FAILED=0
mkdir -p "$OUT"
exec > >(tee "${OUT}/${LOG}") 2>&1

fail() {
  echo "::error::$*"
  # At the first fault: who holds each port, and where a test app hung. Neither is in the log.
  if [ "$FAILED" = 0 ]; then
    timeout 30 adb shell "su 0 ss -anutp || ss -anut" > "${OUT}/first-fault-sockets.txt" 2>&1
    timeout 30 adb shell dumpsys dropbox --print data_app_anr > "${OUT}/first-fault-anr.txt" 2>&1
<<<<<<< HEAD
    # The log kept at the end has lost the first minutes by then.
    timeout 60 adb logcat -d -t 6000 > "${OUT}/first-fault-logcat.txt" 2>&1
=======
    # A later section clears logcat, so what led here is kept now.
    timeout 30 adb logcat -d > "${OUT}/first-fault-logcat.txt" 2>&1
>>>>>>> pr222
  fi
  FAILED=1
}
root() { adb shell su 0 "$@"; }
vpn() { adb shell am broadcast -n "${VPN}/io.relay.app.testvpn.TestVpnControl" -a "$@" | tr -d '\r' | grep 'Broadcast completed'; }
must() {
  local want="$1" got; shift
  got="$(vpn "$@")"
  [[ "$got" == *"data=\"${want}\""* ]] || fail "The test VPN did not do '$*': $got"
}

# The PC: the Windows app's own cable code, and a small WireGuard client.
build_the_pc() {
  dotnet build windows/Relay.E2E.Tests/Relay.E2E.Tests.csproj -c Release -v q > "${OUT}/cable-build.log" 2>&1 &
  local cable_build=$!
  ( cd wg && CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -o "${WORK}/vpnlab" ./cmd/vpnlab ) || exit 1
  wait "$cable_build" || { cat "${OUT}/cable-build.log"; fail "the PC's half of the cable would not build"; }
  wait
  adb push "${WORK}/vpnlab" "$LAB" >/dev/null
  adb shell chmod 755 "$LAB"
}

# What the phone pays for each process that is there, in KB of PSS.
memory() {
  local name pid
  adb shell command -v su >/dev/null || return 0 # Reading it takes root.
  for name in "$PKG" "${PKG}:lan" "${PKG}:helper" shizuku_server shevery_server moe.shizuku.privileged.api; do
    pid="$(adb shell pidof "$name" | tr -d '\r' | cut -d' ' -f1)"
    [ -n "$pid" ] && echo "memory [$1] $name $(root cat "/proc/${pid}/smaps_rollup" | awk '/^Pss:/ {print $2}') KB"
  done
  # What a helper's memory is, largest first.
  pid="$(adb shell "pgrep -f '^${PKG}:[lh]'" | tr -d '\r' | head -1)"
  [ -z "$pid" ] || root cat "/proc/${pid}/smaps" | tr -d '\r' | awk '
    /^[0-9a-f]+-[0-9a-f]+ / {name = $6 == "" ? "(no name)" : $6; sub(/.*\//, "", name)}
    /^Pss:/ {pss[name] += $2}
    END {for (n in pss) print pss[n], n}' | sort -rn | head -12 | sed "s/^/memory of the helper: /"
  # The starter is a shell and what it waits in.
  local sum=0 one
  for pid in $(adb shell "pgrep -f '[r]elay-helper-starter|127.0.0.1 -[p] 47656'" | tr -d '\r'); do
    one="$(root cat "/proc/${pid}/smaps_rollup" 2>/dev/null | awk '/^Pss:/ {print $2}')"
    sum=$((sum + ${one:-0}))
  done
  [ "$sum" = 0 ] || echo "memory [$1] starter $sum KB"
}

# One session. $1 label, $2 whether the helper is on, $3 what the PC must end in,
# $4... the PC's command. The helper is true or false for Shizuku's, and for Relay's own
# (ADR-0017) own-ask, own-allowed or own-denied: what the person has said when the session starts.
# own-absent is allowed too, with nothing on the phone that has started it.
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
  # By the start of the line: the starter's holds the helper's name too.
  if [ -n "${KILL_HELPER:-}" ]; then adb shell "pkill -f '^${PKG}:[lh]'"; sleep "${KILL_WAIT:-7}"; fi
  timeout "${LIMIT:-70}" "$@" > "$said" 2>&1
  tr -d '\r' < "$said" | sed 's/^/the PC: /'
  adb shell ps -A -o USER,PID,NAME | grep -E "${PKG}:(lan|helper)" | sed 's/^/helper process: /'
  [ "$helper" = false ] || memory "$label"
  adb shell run-as "$PKG" touch "${EVIDENCE}/host-done"
  wait "$runner"
  grep -q '^OK (' "${WORK}/device" || { cat "${WORK}/device"; fail "$label: the phone's half did not pass"; }
  grep -q "$want" "$said" || fail "$label: the PC should have ended in '$want'"
  if [ "$want" = "ANSWERED THROUGH THE VPN" ]; then
    local seen; seen="$(vpn SEEN)"
    grep -q '>203\.0\.113\.7:7007 ' <<< "$seen" || fail "$label: what the PC sent did not enter the VPN: $seen"
    [ "$helper" = false ] || grep -q '^beacon: .*"port":51822' "$said" || fail "$label: the helper did not answer the PC's probe"
  fi
  # daemon(false): it must not outlive the session it served.
  sleep 1
  if adb shell ps -A -o NAME | grep -qE "${PKG}:(lan|helper)"; then fail "$label: the helper is still running"; fi
}

OK="ANSWERED THROUGH THE VPN"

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
open_the_link() {
  # The link the host can reach, as in vpn-reply-path.sh.
  adb shell svc wifi disable
  for _ in $(seq 1 20); do
    adb shell ip route get 10.0.2.2 2>/dev/null | grep -q '10\.0\.2\.15' && break
    sleep 1
  done
  # These are inside the range the host hands out to any socket that asks, and a port
  # somebody holds is a redirect the emulator refuses. That read as "NO HANDSHAKE".
  sudo sysctl -qw net.ipv4.ip_local_reserved_ports=47654,47655,51820,51822
  # The same on the phone. Relay passes over a tunnel port another app holds, but the
  # redirects below are to these four and no others.
  root sysctl -w net.ipv4.ip_local_reserved_ports=47654,47655,51820,51822 || true
  for forward in udp:47654 tcp:47655 udp:51820 udp:51822; do redirect "$forward"; done
  adb shell appops set "$VPN" ACTIVATE_VPN allow
}

close_the_link() {
  for forward in udp:47654 tcp:47655 udp:51820 udp:51822; do adb emu redir del "$forward" >/dev/null; done
  adb shell svc wifi enable
  for _ in $(seq 1 20); do
    adb shell ip -4 -o addr show wlan0 2>/dev/null | grep -q inet && break
    sleep 1
  done
}
