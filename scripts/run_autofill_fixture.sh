#!/usr/bin/env bash
# Sourced only on the dedicated, disposable GitHub API 35 emulator. No user data.
run_autofill_fixture() (
  [[ "$GITHUB_ACTIONS" == true && "$SUITE" == full && "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ &&
     "$(adb_cmd shell getprop ro.boot.qemu | tr -d '\r')" == 1 &&
     "$(adb_cmd shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]] || exit 1
  component='dev.m0browser.test/.FixtureAutofillService'
  report='test-results/autofill-fixture.txt'
  autofill_service() { adb_cmd shell settings get secure autofill_service | tr -d '\r'; }
  original=$(autofill_service) || exit 1
  [[ -z "$original" || "$original" == null || "$original" =~ ^[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+$ ]] || exit 1
  printf 'original=%s\n' "$original" > "$report" || exit 1
  restore_autofill_fixture() {
    local failed=0 restored
    if [[ "$original" == null ]]; then
      adb_cmd shell settings delete secure autofill_service || failed=1
    else
      adb_cmd shell "settings put secure autofill_service '$original'" || failed=1
    fi
    adb_cmd shell pm default-state --user 0 "$component" || failed=1
    restored=$(autofill_service) || failed=1
    printf 'restored=%s\n' "$restored" >> "$report"
    if [[ "$restored" != "$original" || "$failed" != 0 ]]; then exit 1; fi
  }
  trap restore_autofill_fixture EXIT
  adb_cmd shell pm enable --user 0 "$component" || exit 1
  adb_cmd shell settings put secure autofill_service "$component" || exit 1
  [[ "$(autofill_service)" == "$component" ]] || exit 1
  echo "fixture=$component" >> "$report"
  failures_before=$FAILURES_COUNT
  run_class "EmulatorAutofillTest" -e autofillFixture true || exit 1
  [[ "$FAILURES_COUNT" == "$failures_before" ]] || exit 1
  grep -q '^OK (1 test)' test-results/instrument-EmulatorAutofillTest.log &&
    grep -q 'rabAutofill=suggestion=true savePrompt=true declined=true' test-results/instrument-EmulatorAutofillTest.log
)

if ! run_autofill_fixture; then
  record_failure 'system autofill fixture or recovery'
fi
