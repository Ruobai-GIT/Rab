#!/usr/bin/env bash
# Sourced by run_emulator_suite.sh. The subshell keeps its EXIT cleanup separate
# from the suite's own report collector even when setup or instrumentation fails.
run_voice_fixture() (
  [[ "$GITHUB_ACTIONS" == true && "$SUITE" == full && "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ &&
     "$(adb_cmd shell getprop ro.boot.qemu | tr -d '\r')" == 1 &&
     "$(adb_cmd shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]] || exit 1
  component='dev.m0browser.test/.FixtureRecognitionService'
  report='test-results/voice-fixture.txt'
  permission='android.permission.RECORD_AUDIO'
  recognizer() { adb_cmd shell settings get secure voice_recognition_service | tr -d '\r'; }
  original=$(recognizer) || exit 1
  previous_ime=$(adb_cmd shell settings get secure show_ime_with_hard_keyboard | tr -d '\r') || exit 1
  [[ "$previous_ime" =~ ^(0|1|null)$ ]] || exit 1
  [[ -z "$original" || "$original" == null || "$original" =~ ^[A-Za-z0-9_.$]+/[A-Za-z0-9_.$]+$ ]] || exit 1
  printf 'original=%s\n' "$original" > "$report" || exit 1

  restore_voice_fixture() {
    local failed=0 restored
    restore_keyboard || failed=1
    # Both APKs start without audio permission on the clean API 35 runner.
    adb_cmd shell pm revoke dev.m0browser "$permission" || failed=1
    adb_cmd shell pm revoke dev.m0browser.test "$permission" || failed=1
    adb_cmd shell pm default-state --user 0 "$component" || failed=1
    if [[ "$original" == null ]]; then
      adb_cmd shell settings delete secure voice_recognition_service || failed=1
    else
      adb_cmd shell "settings put secure voice_recognition_service '$original'" || failed=1
    fi
    restored=$(recognizer) || failed=1
    printf 'restored=%s\n' "$restored" >> "$report"
    if [[ "$restored" != "$original" || "$failed" != 0 ]]; then exit 1; fi
  }
  trap restore_voice_fixture EXIT
  adb_cmd shell settings put secure show_ime_with_hard_keyboard 1 || exit 1
  adb_cmd shell pm enable --user 0 "$component" || exit 1
  # The provider has to pass Android's audio permission check even though the
  # fixture never opens a microphone. Rab itself gets the real permission dialog.
  adb_cmd shell pm grant dev.m0browser.test "$permission" || exit 1
  adb_cmd shell settings put secure voice_recognition_service "$component" || exit 1
  [[ "$(recognizer)" == "$component" ]] || exit 1
  echo "fixture=$component" >> "$report"
  failures_before=$FAILURES_COUNT
  run_class "EmulatorVoiceTest" -e voiceFixture true || exit 1
  [[ "$FAILURES_COUNT" == "$failures_before" ]] || exit 1
  grep -q '^OK (1 test)' test-results/instrument-EmulatorVoiceTest.log &&
    grep -q 'voiceFallback=unavailable=true keyboard=true settings=false sameTab=true' test-results/instrument-EmulatorVoiceTest.log &&
    grep -q 'voiceResult=denied=true retry=true SpeechRecognizer=true synthetic=true editable=true sameTab=true' \
      test-results/instrument-EmulatorVoiceTest.log
)

if ! run_voice_fixture; then
  record_failure 'system voice input fixture or recovery'
fi
