#!/usr/bin/env bash
# Diagnostic tooling only. Never use this job or its result as release evidence.
set +x
set -euo pipefail
umask 077
[[ "${VAULT_DIAGNOSTIC:-}" == true && "${GITHUB_ACTIONS:-}" == true &&
   "${GITHUB_JOB:-}" == vault-upgrade && "${GITHUB_REPOSITORY:-}" == Ruobai-GIT/Rab &&
   "${GITHUB_REF:-}" == refs/heads/ci/vault-127-diagnostic &&
   "${SOURCE_RUN_ID:-}" == 53283263437 && "${SOURCE_RUN_NUMBER:-}" == 127 &&
   "${SOURCE_HEAD_SHA:-}" == 99475b043857d5c9dad635f1e856577b46bc2109 ]] || {
  echo 'Refusing an unbound vault diagnostic context' >&2
  exit 1
}
python3 - <<'PY'
import concurrent.futures, hashlib, json, os, pathlib, re, signal, subprocess, threading, time

SOURCE_SCRIPT_SHA = '5784129d8e9a171b1e77257b0e2879bbbb9533ce9b39460fe0f4393362d43086'
SOURCE_NUMBER = 127
root = pathlib.Path('test-results/vault-127-diagnostic')
root.mkdir(parents=True, exist_ok=True)
source = pathlib.Path('scripts/run_vault_upgrade.sh').read_bytes()
assert hashlib.sha256(source).hexdigest() == SOURCE_SCRIPT_SHA
old = b'candidate=$((20000 + GITHUB_RUN_NUMBER))'
new = b'validated_source_number=127\ncandidate=$((20000 + validated_source_number))'
assert source.count(old) == 1
derived = source.replace(old, new)
assert derived.replace(new, old) == source
generated = pathlib.Path('.vault-127-original-diagnostic.sh')
generated.write_bytes(derived)
(root / 'script-binding.json').write_text(json.dumps({
    'diagnostic': True, 'release_evidence': False,
    'original_script_sha256': SOURCE_SCRIPT_SHA,
    'derived_script_sha256': hashlib.sha256(derived).hexdigest(),
    'only_source_change': 'candidate version uses validated source run number 127',
    'tooling_run_number': os.environ['GITHUB_RUN_NUMBER'], 'source_run_number': SOURCE_NUMBER,
    'bridge_observation': 'unknown; original test APK provides no external bridge probe',
}, indent=2) + chr(10), encoding='utf-8')

def adb(serial, *args, limit=0.8):
    command = ['adb'] + (['-s', serial] if serial else []) + list(args)
    try:
        result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                timeout=limit, check=False)
        if result.returncode == 0 and len(result.stdout) <= 2 * 1024 * 1024:
            return result.stdout.decode('utf-8', errors='replace')
    except (subprocess.TimeoutExpired, OSError):
        pass
    return ''

def package_class(package):
    if package in ('dev.m0browser', 'com.android.systemui', 'com.android.settings'):
        return package
    if package in ('com.google.android.apps.nexuslauncher', 'com.android.launcher3', 'com.android.launcher'):
        return 'launcher'
    return 'other'

def parse_states(window, policy, activity, power):
    focus_line = next((line for line in window.splitlines() if 'mCurrentFocus=' in line), '')
    match = re.search(r'\b([A-Za-z][A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+', focus_line)
    focus_package = package_class(match.group(1)) if match else 'other'
    keyguard = re.search(r'\b(?:mKeyguardShowing|keyguardShowing|mShowingLockscreen)=(true|false)\b', policy)
    if keyguard is None:
        for label in ('KeyguardServiceDelegate', 'mKeyguardDelegate'):
            block = policy.partition(label)[2]
            keyguard = re.search(r'(?m)^\s*(?:showing|mShowing)=(true|false)\b', block)
            if keyguard:
                break
    wake = re.search(r'\bmWakefulness=(Awake|Asleep|Dozing|Dreaming)\b', power)
    resumed_lines = [line for line in activity.splitlines() if 'mResumedActivity' in line or 'topResumedActivity' in line]
    focused_lines = [line for line in activity.splitlines() if 'mFocusedApp=' in line]
    return {
        'focus_package': focus_package, 'focus_known': match is not None,
        'keyguard_showing': keyguard.group(1) == 'true' if keyguard else None,
        'power_awake': wake.group(1) == 'Awake' if wake else None,
        'rab_resumed': any('dev.m0browser/' in line for line in resumed_lines) if resumed_lines else None,
        'rab_focused_activity': any('dev.m0browser/' in line for line in focused_lines) if focused_lines else None,
        'window_dump_available': bool(window), 'policy_dump_available': bool(policy),
        'activity_dump_available': bool(activity), 'power_dump_available': bool(power),
        'bridge': 'unknown',
    }

# The parser emits fixed keys, enums and booleans only; never forward source text.
sentinel = 'PRIVATE_SENTINEL_624891_test-password-marker'
probe = parse_states('mCurrentFocus=Window{secret u0 com.android.systemui/.Keyguard ' + sentinel + '}',
                     'KeyguardServiceDelegate\n  showing=true\n' + sentinel,
                     'mResumedActivity: ActivityRecord{dev.m0browser/.MainActivity ' + sentinel + '}',
                     'mWakefulness=Awake ' + sentinel)
assert sentinel not in json.dumps(probe) and probe['keyguard_showing'] is True
assert probe['focus_package'] == 'com.android.systemui' and probe['rab_resumed'] is True
assert set(parse_states('', '', '', '').values()) <= {'other', 'unknown', None, False}
missing_activity_fields = parse_states('', '', 'activity dump without state fields', '')
assert missing_activity_fields['rab_resumed'] is None and missing_activity_fields['rab_focused_activity'] is None

stop = threading.Event()
started = time.monotonic()
samples = root / 'readiness.jsonl'
def monitor():
    with samples.open('w', encoding='utf-8') as output, concurrent.futures.ThreadPoolExecutor(max_workers=4) as workers:
        while not stop.is_set():
            tick = time.monotonic()
            inventory = adb(None, 'devices').replace('\r', '').strip().splitlines()
            serial = None
            if len(inventory) == 2:
                matched = re.fullmatch(r'(emulator-[0-9]+)\s+device', inventory[1])
                if matched:
                    serial = matched.group(1)
            values = ['', '', '', '']
            if serial:
                commands = [('shell', 'dumpsys', 'window', 'windows'), ('shell', 'dumpsys', 'window', 'policy'),
                            ('shell', 'dumpsys', 'activity', 'activities'), ('shell', 'dumpsys', 'power')]
                futures = [workers.submit(adb, serial, *command) for command in commands]
                values = [future.result() for future in futures]
            record = {'diagnostic': True, 'elapsed_ms': round((tick - started) * 1000),
                      'single_emulator_present': serial is not None, **parse_states(*values)}
            output.write(json.dumps(record, separators=(',', ':')) + chr(10))
            output.flush()
            stop.wait(max(0, 1 - (time.monotonic() - tick)))

thread = threading.Thread(target=monitor, daemon=True)
thread.start()
process = None
rc = 1
def interrupt(signum, frame):
    if process is not None and process.poll() is None:
        process.terminate()
signal.signal(signal.SIGTERM, interrupt)
signal.signal(signal.SIGINT, interrupt)
try:
    process = subprocess.Popen(['bash', str(generated)])
    try:
        rc = process.wait(timeout=400)
    except subprocess.TimeoutExpired:
        process.terminate()
        try:
            process.wait(timeout=45)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        rc = 1
finally:
    stop.set()
    thread.join(timeout=5)
    generated.unlink(missing_ok=True)
    report = pathlib.Path('test-results/vault-upgrade/result.txt')
    fields = {}
    if report.is_file():
        fields = dict(line.split('=', 1) for line in report.read_text(encoding='utf-8').splitlines() if '=' in line)
    def number(key):
        value = fields.get(key, '')
        return int(value) if re.fullmatch(r'[0-9]{1,12}', value) else None
    stage = fields.get('stage')
    if stage not in ('artifacts', 'emulator', 'fresh_state', 'baseline_install', 'fixture', 'seed', 'update', 'verify', 'compare', 'complete'):
        stage = 'unknown'
    summary = {
        'diagnostic': True, 'release_evidence': False,
        'source_run_id': 53283263437, 'source_run_number': SOURCE_NUMBER,
        'source_revision': '99475b043857d5c9dad635f1e856577b46bc2109',
        'tooling_run_id': os.environ['GITHUB_RUN_ID'], 'tooling_revision': os.environ['GITHUB_SHA'],
        'original_script_sha256': SOURCE_SCRIPT_SHA,
        'exit_success': rc == 0, 'stage': stage,
        'before_version_code': number('before_version_code'), 'after_version_code': number('after_version_code'),
        'before_uid': number('before_uid'), 'after_uid': number('after_uid'),
        'seed_reported_success': fields.get('seed', '').startswith('phase=seed '),
        'verify_reported_success': fields.get('verify', '').startswith('phase=verify '),
        'lock_restored': fields.get('lock_restored') == 'true',
        'bridge': 'unknown', 'default_127_test_apk_unchanged': True,
    }
    (root / 'result.json').write_text(json.dumps(summary, indent=2) + chr(10), encoding='utf-8')
    print('Vault readiness diagnostic finished; diagnostic=true, release_evidence=false; stage=' + stage)
raise SystemExit(0 if rc == 0 else 1)
PY
