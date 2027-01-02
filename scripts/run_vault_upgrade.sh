#!/usr/bin/env bash
# One disposable GitHub emulator. Keep the same test APK, app UID and lock
# across both phases. No raw instrumentation or locksettings output is saved.
set +x
set -euo pipefail
umask 077

if [[ "${GITHUB_ACTIONS:-}" != true || "${GITHUB_JOB:-}" != vault-upgrade ||
      "${GITHUB_REPOSITORY:-}" != Ruobai-GIT/Rab || ! "${GITHUB_SHA:-}" =~ ^[a-f0-9]{40}$ ||
      ! "${GITHUB_RUN_ID:-}" =~ ^[1-9][0-9]*$ || ! "${GITHUB_RUN_NUMBER:-}" =~ ^[1-9][0-9]{0,8}$ ]]; then
  echo 'Refusing to run outside the Rab vault upgrade job' >&2
  exit 1
fi
candidate=$((20000 + GITHUB_RUN_NUMBER))
[[ $candidate -gt 20107 ]] || { echo 'Unexpected candidate version' >&2; exit 1; }

baseline=baseline/Rab-0.2.102-release.apk
app=apks/android-app-release.apk
tests=apks/android-app-release-androidTest.apk
out=test-results/vault-upgrade
mkdir -p test-results
mkdir "$out"
stage=artifacts
lock_restored=not_set
unset old_hash new_hash test_hash old_code new_code old_uid new_uid seed verify

# The sole untargeted adb operation is host-side device enumeration. Reject
# other devices, including offline and unauthorized entries, before using -s.
device() {
  local limit=$1
  shift
  timeout -k 5 "$limit" adb -s "$serial" "$@" 2>/dev/null | tr -d '\r'
}
no_lock() {
  # No --old and no input. A user with a lock credential cannot pass this check.
  device 20 shell locksettings verify --user 0 | grep -Fx 'Lock credential verified successfully' >/dev/null
}
finish() {
  local rc=$? result=FAIL
  trap - EXIT
  trap '' INT TERM HUP
  if [[ $lock_restored == pending || $lock_restored == setting ]]; then
    # If setup was interrupted the shell may have missed the device's reply.
    if [[ $lock_restored == setting ]] && no_lock; then
      lock_restored=true
    elif device 30 shell locksettings clear --user 0 --old "$pin" | grep -F 'Lock credential cleared' >/dev/null && no_lock; then
      lock_restored=true
    else
      lock_restored=false
      rc=1
    fi
  fi
  if [[ $rc == 0 && $stage == complete && $lock_restored == true ]]; then
    result=PASS
  else
    rc=1
  fi
  {
    printf 'run_id=%s\nrun_number=%s\ncommit=%s\n' "$GITHUB_RUN_ID" "$GITHUB_RUN_NUMBER" "$GITHUB_SHA"
    printf 'before_sha256=%s\nafter_sha256=%s\ntest_sha256=%s\n' "${old_hash:-}" "${new_hash:-}" "${test_hash:-}"
    printf 'before_version_code=%s\nafter_version_code=%s\n' "${old_code:-}" "${new_code:-}"
    printf 'before_uid=%s\nafter_uid=%s\n' "${old_uid:-}" "${new_uid:-}"
    printf 'seed=%s\nverify=%s\n' "${seed:-}" "${verify:-}"
    printf 'stage=%s\nlock_restored=%s\nresult=%s\n' "$stage" "$lock_restored" "$result"
  } > "$out/result.txt"
  printf 'Vault upgrade %s (stage=%s, lock_restored=%s)\n' "$result" "$stage" "$lock_restored"
  exit "$rc"
}
trap finish EXIT
trap 'exit 1' INT TERM HUP

old_hash=$(sha256sum "$baseline" | cut -d' ' -f1)
new_hash=$(sha256sum "$app" | cut -d' ' -f1)
test_hash=$(sha256sum "$tests" | cut -d' ' -f1)
[[ $old_hash == 311b03ccc93f4222ae1e192f7cf6f1c05e13710f90ec6a34152b1f96079cfc19 && $old_hash != "$new_hash" ]]

stage=emulator
inventory=$(timeout -k 5 20 adb devices 2>/dev/null | tr -d '\r')
serial=${inventory#*$'\n'}
serial=${serial%%$'\t'*}
[[ $serial =~ ^emulator-[0-9]+$ && $inventory == $'List of devices attached\n'"$serial"$'\tdevice' ]]
[[ $(device 15 shell getprop ro.boot.qemu) == 1 && $(device 15 shell getprop ro.build.version.sdk) == 35 &&
   $(device 15 shell getprop ro.product.cpu.abi) == x86_64 && $(device 15 shell getprop sys.boot_completed) == 1 &&
   $(device 15 shell am get-current-user) == 0 ]]

stage=fresh_state
device 20 shell pm list packages -u | awk '
  $1=="package:android" { base_pkg=1 }
  $1=="package:dev.m0browser" || $1=="package:dev.m0browser.test" { existing=1 }
  END { exit !(base_pkg && !existing) }'
no_lock

app_uid() {
  device 20 shell pm list packages -U dev.m0browser | awk '
    $1=="package:dev.m0browser" && $2 ~ /^uid:[0-9]+$/ { print substr($2,5) }'
}
app_code() {
  device 30 shell dumpsys package dev.m0browser | awk '
    $1 ~ /^versionCode=[0-9]+$/ { split($1,v,"="); print v[2]; found++ }
    END { exit (found!=1) }'
}
check_status() {
  local phase=$1 code=$2 uid=$3 log=$4 payload pattern
  # AndroidJUnitRunner may prefix the first status with the test class name.
  [[ $(grep -c '^OK (' <<< "$log") == 1 ]] && grep -Fxq 'OK (1 test)' <<< "$log" || return 1
  [[ $log != *'FAILURES!!!'* && $log != *'INSTRUMENTATION_FAILED'* && $log != *'INSTRUMENTATION_ABORTED'* ]] || return 1
  [[ $log == *'INSTRUMENTATION_STATUS: rabVaultUpgrade='* ]] || return 1
  payload=${log#*rabVaultUpgrade=}
  [[ $payload != *rabVaultUpgrade=* ]] || return 1
  payload=${payload%%$'\n'*}
  pattern="^phase=$phase code=$code uid=$uid ciphertext=([0-9a-f]{64}) row=([0-9a-f]{64}) authenticated=true read=true locked=true$"
  [[ $payload =~ $pattern ]] || return 1
  printf '%s' "$payload"
}
check_ready() {
  local phase=$1 log=$2 line payload= count=0 pattern snapshot number
  local outcome samples transitions first last
  number='(0|[1-9][0-9]{0,5})'
  snapshot='b[01]f[01]l(INITIALIZED|CREATED|STARTED|RESUMED|DESTROYED)p[01]x[01]d[01]'
  pattern="^phase=$phase outcome=(ready|failed) samples=$number transitions=$number first=(unknown|$snapshot) last=(unknown|$snapshot)$"
  while IFS= read -r line; do
    [[ $line == *rabVaultReady* ]] || continue
    count=$((count + 1))
    [[ $count == 1 && $line == *'INSTRUMENTATION_STATUS: rabVaultReady='* ]] || return 1
    payload=${line#*INSTRUMENTATION_STATUS: rabVaultReady=}
    [[ ${#payload} -le 498 && $payload =~ $pattern ]] || return 1
  done <<< "$log"
  [[ $count == 1 ]] || return 1
  # The regex fixes field order and characters before splitting or arithmetic.
  read -r _ outcome samples transitions first last <<< "$payload"
  outcome=${outcome#outcome=}
  samples=${samples#samples=}
  transitions=${transitions#transitions=}
  first=${first#first=}
  last=${last#last=}
  if [[ $samples == 0 ]]; then
    [[ $transitions == 0 && $first == unknown && $last == unknown ]] || return 1
  else
    [[ $first != unknown && $last != unknown && $transitions -lt $samples ]] || return 1
  fi
  [[ $transitions != 0 || $first == "$last" ]] || return 1
  [[ $outcome != ready || ( $samples != 0 && $last == b1f1* ) ]] || return 1
  # Only the validated ASCII record reaches CI; raw stdout stays in memory.
  printf 'rabVaultReady=%s\n' "$payload" >&2
  [[ $outcome == ready ]] && return 0
  return 2
}
run_phase() {
  local phase=$1 code=$2 uid=$3 log rc=0 ready_rc=0
  log=$(device 180 shell am instrument -w -e class dev.m0browser.test.EmulatorPasswordVaultTest \
    -e vaultUpgradePhase "$phase" -e vaultUpgradeCode "$candidate" -e vaultUpgradeId "$marker" \
    dev.m0browser.test/androidx.test.runner.AndroidJUnitRunner) || rc=$?
  check_ready "$phase" "$log" || ready_rc=$?
  if [[ $ready_rc == 1 ]]; then
    echo 'Invalid vault readiness protocol' >&2
  fi
  if [[ $rc == 0 && $ready_rc == 0 ]] && check_status "$phase" "$code" "$uid" "$log"; then
    return 0
  fi
  # Only source locations, never exception messages, arguments or form data.
  echo "Vault upgrade instrumentation failed ($phase)" >&2
  grep -Eo '\((EmulatorPasswordVaultTest|RabPasswordVault|MainActivity)\.kt:[1-9][0-9]{0,3}\)' \
    <<< "$log" | sort -u | sed -n '1,8p' >&2 || true
  return 1
}

stage=baseline_install
device 120 install "$baseline" | grep -Fx 'Success' >/dev/null
device 120 install -t "$tests" | grep -Fx 'Success' >/dev/null
old_uid=$(app_uid)
old_code=$(app_code)
[[ $old_uid =~ ^[1-9][0-9]+$ && $old_code == 20102 ]]

stage=fixture
marker=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
[[ $marker =~ ^[0-9a-f]{32}$ ]]
# Same synthetic credential as run_vault_fixture.sh. Never supply an old
# credential when setting it, and restore it only on this disposable emulator.
pin=624891
no_lock
lock_restored=setting
device 30 shell locksettings set-pin --user 0 "$pin" | grep -F 'Pin set' >/dev/null
lock_restored=pending
device 15 shell input keyevent 82 >/dev/null

stage=seed
seed=$(run_phase seed "$old_code" "$old_uid")
stage=update
device 120 install -r "$app" | grep -Fx 'Success' >/dev/null
new_uid=$(app_uid)
new_code=$(app_code)
[[ $new_uid == "$old_uid" && $new_code == "$candidate" ]]
stage=verify
verify=$(run_phase verify "$new_code" "$new_uid")
stage=compare
[[ ${seed#* ciphertext=} == "${verify#* ciphertext=}" ]]
stage=complete
