#!/usr/bin/env bash
# This synthetic lock credential exists solely on the disposable GitHub API 35 emulator.
run_vault_fixture() (
  [[ "$GITHUB_ACTIONS" == true && "$SUITE" == full && "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ &&
     "$(adb_cmd shell getprop ro.boot.qemu | tr -d '\r')" == 1 &&
     "$(adb_cmd shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]] || exit 1
  report='test-results/vault-fixture.txt'
  pin='624891'
  # Never replace an existing credential. Setting without --old fails in that case.
  adb_cmd shell locksettings set-pin "$pin" > "$report" || exit 1
  grep -q 'Pin set' "$report" || exit 1
  restore_vault_fixture() {
    adb_cmd shell locksettings clear --old "$pin" >> "$report" || exit 1
    grep -q 'Lock credential cleared' "$report" || exit 1
  }
  trap restore_vault_fixture EXIT
  adb_cmd shell input keyevent 82 || exit 1
  failures_before=$FAILURES_COUNT
  run_class "EmulatorPasswordVaultTest" -e vaultFixture true || exit 1
  [[ "$FAILURES_COUNT" == "$failures_before" ]] || exit 1
  grep -q '^OK (1 test)' test-results/instrument-EmulatorPasswordVaultTest.log &&
    grep -q 'rabVault=auth=true encrypted=true metadataEncrypted=true fill=true originBound=true update=true locked=true tamperRetained=true missingKeyRetained=true' \
      test-results/instrument-EmulatorPasswordVaultTest.log &&
    grep -q 'rabVaultSave=credentialOnly=true cancelledCleanly=true retry=true reopened=true updatedReopened=true' \
      test-results/instrument-EmulatorPasswordVaultTest.log
)

if ! run_vault_fixture; then
  record_failure 'local password vault fixture or credential recovery'
fi
