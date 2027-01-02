"""Recompute all Rab gates in Actions; optionally publish reviewed results.

This job neither builds the app nor starts an emulator. Publishing requires
explicit publish mode, a fixed main revision, and reviewed release-note SHA256.
The original artifact ZIPs stay on the hosted runner and are never exported.
"""
from pathlib import Path, PurePosixPath
import argparse
import hashlib
import importlib.util
import json
import os
import re
import runpy
import shutil
import subprocess
import sys
import time
import zipfile
from candidate_config import load as load_candidate

REVISION = BUILD = RERUN = TOOL_BRANCH = VERSION = ARTIFACT_NAME = None
REPOSITORY = 'Ruobai-GIT/Rab'
CONFIG = None
CONFIG_SHA256 = None
VALIDATORS = (
    'acquire-artifacts.py', 'verify-motion-package.py', 'verify-vault-results.py',
    'rab_safari_tests.py', 'rab_upgrade_evidence.py', 'check-overview-chrome.py',
    'check-portrait-landing.py', 'prepare-motion-release.py', 'prepare-onboarding-release.py',
)
PUBLICATION_SCRIPTS = ('publish-motion.py', 'rab_cloud.py', 'sync-onboarding-homepage.py', 'sync-motion-homepage.py')
ALL_SCRIPTS = VALIDATORS + PUBLICATION_SCRIPTS
HOMEPAGE_DATA_FILES = ('candidate-binding.json',)
ARTIFACTS = {}
README_SHOTS = (
    ('welcome-01-start.png', 'welcome.png'), ('motion-58-web-menu.png', 'menu.png'),
    ('welcome-10-more.png', 'more.png'), ('download-02-progress.png', 'downloads.png'),
    ('rab-extensions.png', 'plugins.png'), ('motion-32-dark-tabs.png', 'tabs.png'),
)
REPORT_NAMES = (
    'run.json', 'jobs.json', 'artifacts.json', 'all-artifacts.json', 'acceptance-rab.json',
    'overview-chrome-check.json', 'portrait-landing-check.json',
)
MAX_EXPORT_BYTES = 80 * 1024 * 1024
BOOTSTRAP = (
    "import runpy,sys; from pathlib import Path; "
    "import rab_safari_tests; rab_safari_tests.REPO=Path(sys.argv.pop(1)); "
    "target=sys.argv.pop(1); sys.argv[0]=target; runpy.run_path(target,run_name='__main__')"
)


def bind_candidate(config, config_sha256):
    global CONFIG, CONFIG_SHA256, REVISION, BUILD, RERUN, TOOL_BRANCH, VERSION, ARTIFACT_NAME, ARTIFACTS, MAX_EXPORT_BYTES
    CONFIG, CONFIG_SHA256 = config, config_sha256
    REVISION = config['revision']
    BUILD, RERUN = (str(config[key]['run_id']) for key in ('build', 'rerun'))
    TOOL_BRANCH, VERSION = config['tooling_branch'], config['version']
    ARTIFACT_NAME = config['export']['artifact_name']
    MAX_EXPORT_BYTES = config['export']['max_bytes']
    ARTIFACTS = {str(config[key]['run_id']): {item['id']: (item['name'], item['bytes'], item['sha256'])
                                          for item in config[key]['artifacts']} for key in ('build', 'rerun')}


def require(value, message):
    if not value:
        raise ValueError(message)


def sha(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def read(path):
    return json.loads(Path(path).read_text('utf-8-sig'))


def write(path, value):
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    Path(path).write_text(json.dumps(value, indent=2, ensure_ascii=False) + '\n', encoding='utf8')


def safe_member(name):
    parsed = PurePosixPath(name)
    require(name and not parsed.is_absolute() and str(parsed) == name
            and '..' not in parsed.parts and '\\' not in name and ':' not in name, 'Unsafe export member')
    return parsed


def selected_member(name):
    safe_member(name)
    if name.startswith('device-info/') and name.endswith('.csv'):
        return True
    families = CONFIG['export']['motion_frame_families'] if CONFIG is not None else ['40', '65', '69', '70', '71']
    if re.fullmatch(r'device-info/motion-(' + '|'.join(map(re.escape, families)) + r')-[^/]+[.]png', name):
        return True
    if name in {'device-info/' + item[0] for item in README_SHOTS}:
        return True
    if re.fullmatch(r'instrument-[A-Za-z0-9_]+(?:-runner)?[.](?:log|txt)', name):
        return True
    if re.fullmatch(r'failure-SafariUiTest_startControlsStayPinnedWhileThePageScrollsAndTheEditorExpands-(?:logcat|windows|exit)[.]txt', name):
        return True
    return name in {
        'suite-summary.json', 'animation-scales.txt', 'upgrade.txt', 'upgrade-after.log',
        'vault-fixture.txt', 'autofill-fixture.txt', 'voice-fixture.txt', 'external-death-tests.log',
        'device-info/address-ime-handoff.txt', 'device-info/address-keyboard.txt',
        'device-info/address-ime-handoff-failure.json', 'device-info/address-back-edit.txt',
        'device-info/address-back-edit-trace.txt', 'device-info/web-keyboard.txt',
        'device-info/keyboard-insets.txt', 'device-info/address-press.txt',
    }


def git(source, *args):
    result = subprocess.run(['git', '-C', str(source), *args], check=True, capture_output=True, text=True, timeout=30)
    return result.stdout.strip()


def source_bindings(source):
    paths = ('android-app/src/androidTest/java/dev/m0browser/test/SafariUiTest.kt',
             'android-app/src/androidTest/java/dev/m0browser/test/AppLinkTest.kt',
             'android-app/src/main/java/dev/m0browser/ui/SafariAddressBar.kt',
             'android-app/src/main/java/dev/m0browser/ui/SafariBrowser.kt',
             'android-app/src/main/java/dev/m0browser/ui/SafariStartRender.kt',
             'android-app/src/main/java/dev/m0browser/ui/SafariMotion.kt',
             'android-app/src/main/java/dev/m0browser/ui/SafariTabOverview.kt',
             'docs/audits/tab-motion.md', 'scripts/check_alignment.py',
             'scripts/make_abi_apk.py', 'scripts/report_apk_size.py')
    hashes = {}
    for relative in paths:
        bound = subprocess.run(['git', '-C', str(source), 'show', REVISION + ':' + relative],
                               check=True, capture_output=True, timeout=30).stdout
        working = (source / relative).read_bytes()
        require(working == bound, 'Working source bytes differ from candidate Git blob: ' + relative)
        blob = git(source, 'rev-parse', REVISION + ':' + relative)
        require(hashlib.sha1(b'blob ' + str(len(bound)).encode('ascii') + bytes((0,)) + bound).hexdigest() == blob,
                'Bound source Git object differs: ' + relative)
        hashes[relative] = {'gitBlob': blob, 'gitBlobBytesSha256': hashlib.sha256(bound).hexdigest(),
                            'workingFileSha256': hashlib.sha256(working).hexdigest(), 'workingBytesEqualGitBlob': True}
    return hashes


def validate_homepage_binding(binding, config):
    def run_id(key):
        value = config[key]['run_id']
        return None if value is None else str(value)
    expected = {'status': config['status'], 'run_number': config['build']['run_number'],
                'version': config['version'], 'revision': config['revision'],
                'build_run': run_id('build'), 'rerun': run_id('rerun')}
    require(binding == expected, 'Homepage data binding differs from the reviewed candidate configuration')


def validate_bundle(bundle):
    manifest = read(bundle / 'bundle-manifest.json')
    require(manifest['revision'] == REVISION and manifest['repository'] == REPOSITORY, 'Bundle identity differs')
    required = {'runner.py', 'candidate_config.py', 'candidate-config.json', 'baseline-prior.json'} | {'validators/' + name for name in ALL_SCRIPTS + HOMEPAGE_DATA_FILES}
    require(set(manifest['files']) == required, 'Unexpected audit bundle inventory')
    require(manifest['candidateConfigSha256'] == CONFIG_SHA256
            and manifest['files']['candidate-config.json'] == CONFIG_SHA256, 'Reviewed configuration binding differs')
    require(manifest['originalGateScripts'] == {name: manifest['files']['validators/' + name] for name in VALIDATORS}, 'Original gate script hash grouping differs')
    require(manifest['publicationScripts'] == {name: manifest['files']['validators/' + name] for name in PUBLICATION_SCRIPTS}, 'Publication script hash grouping differs')
    require(manifest['publicationDataFiles'] == {name: manifest['files']['validators/' + name] for name in HOMEPAGE_DATA_FILES}, 'Publication data hash grouping differs')
    for relative, expected in manifest['files'].items():
        safe_member(relative)
        path = bundle / relative
        require(path.is_file() and not path.is_symlink() and sha(path) == expected, 'Audit bundle file differs: ' + relative)
    validate_homepage_binding(read(bundle / 'validators/candidate-binding.json'), CONFIG)
    return manifest


def verify_artifacts(base, run_id):
    root = base / run_id
    info = read(root / 'run.json')
    require(info['id'] == int(run_id) and info['head_sha'] == REVISION
            and info['head_branch'] == 'feat/safari-ui' and info['conclusion'] == 'success', 'Run identity differs')
    run_config = CONFIG['build' if run_id == BUILD else 'rerun']
    attempt = run_config['run_attempt']
    require(type(info['run_attempt']) is int and info['run_attempt'] == attempt, 'Selected workflow attempt differs')
    require(info['path'] == run_config['workflow'], 'Selected workflow path differs')
    if run_id == BUILD:
        require(info['run_number'] == CONFIG['build']['run_number'], 'Selected build version differs')
    jobs = read(root / 'jobs.json')
    require(all(job['run_id'] == int(run_id) and job['head_sha'] == REVISION
                and type(job['run_attempt']) is int and job['run_attempt'] == attempt for job in jobs),
            'Workflow job ownership or attempt differs')
    api35_jobs = [job for job in jobs if job['name'].startswith('emulator-tests (api35_x86_64_full_suite,')]
    require(len(api35_jobs) == 1, 'Expected one API35 job')
    api35_job = api35_jobs[0]
    require(api35_job['status'] == 'completed' and api35_job['conclusion'] == 'success'
            and api35_job['id'] == run_config['api35_job_id'], 'Successful API35 job differs')
    expected = ARTIFACTS[run_id]
    records = read(root / 'artifacts.json')
    require({item['id'] for item in records} == set(expected) and len(records) == len(expected), 'Selected artifact IDs differ')
    result = []
    for item in records:
        name, size, digest = expected[item['id']]
        require(item['name'] == name and item['size_in_bytes'] == size and item['digest'] == 'sha256:' + digest, 'Pinned artifact metadata differs')
        if name == 'm0-test-results-api35_x86_64_full_suite':
            times = [api35_job['started_at'], item['created_at'], api35_job['completed_at']]
            require(all(isinstance(value, str) and re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z', value) for value in times)
                    and times[0] <= times[1] <= times[2], 'API35 artifact was not created in the selected successful job')
        archive = root / (name + '.zip')
        require(archive.is_file() and archive.stat().st_size == size and sha(archive) == digest, 'Full artifact ZIP digest differs')
        result.append({'run': int(run_id), 'id': item['id'], 'name': name, 'bytes': size, 'sha256': digest,
                       'verification': 'complete-archive-sha256', 'revision': REVISION, 'runAttempt': attempt})
    return result


def execute(base, source, token, script, arguments, calls, bootstrap=False, homepage_token=False):
    require(script in ALL_SCRIPTS, 'Unknown validator or publication script')
    require(not homepage_token or script == 'sync-motion-homepage.py', 'Environment token is restricted to the homepage integration')
    script_path = base / script
    require(script_path.is_file(), 'Validator is absent')
    argv = [sys.executable, '-B']
    if bootstrap:
        argv += ['-c', BOOTSTRAP, str(source), str(script_path)]
    else:
        argv += [str(script_path)]
    argv += list(arguments)
    # The token is never an argument, file, log, or inherited child environment.
    child_env = {key: value for key, value in os.environ.items() if key not in ('GITHUB_TOKEN', 'RAB_GITHUB_TOKEN')}
    if homepage_token:
        child_env['RAB_GITHUB_TOKEN'] = token
    child_env['PYTHONDONTWRITEBYTECODE'] = '1'
    child_env['PYTHONUNBUFFERED'] = '1'
    print('Running unchanged validator:', script, ' '.join(arguments), flush=True)
    started = time.monotonic()
    result = subprocess.run(argv, cwd=base, input=(token + '\n').encode('utf8'),
                            env=child_env, timeout=3 * 60 * 60, check=False)
    calls.append({'validator': script, 'arguments': list(arguments), 'sha256': sha(script_path),
                  'category': 'original-gate' if script in VALIDATORS else 'publication-or-homepage',
                  'exitCode': result.returncode, 'durationSeconds': round(time.monotonic() - started, 3),
                  'sourcePathBinding': 'checked candidate checkout' if bootstrap else 'original validator behavior'})
    require(result.returncode == 0, 'Validator failed: ' + script)


def validate_publication_inputs(mode, expected_main, reviewed_notes_sha256):
    require(mode in ('verify', 'publish'), 'Unsupported audit mode')
    if mode == 'publish':
        require(isinstance(expected_main, str) and re.fullmatch(r'[a-f0-9]{40}', expected_main), 'Publishing requires the complete reviewed main SHA')
        require(isinstance(reviewed_notes_sha256, str) and re.fullmatch(r'[a-f0-9]{64}', reviewed_notes_sha256), 'Publishing requires the complete reviewed release-note SHA256')


def checked_release(api, token, tag, expected_id=None):
    release = api('/releases/latest', token=token)
    require(release['tag_name'] == tag and release['target_commitish'] == REVISION
            and not release['draft'] and not release['prerelease'], 'Published latest release identity differs')
    if expected_id is not None:
        require(release['id'] == expected_id, 'Published release changed during verification')
    ref = api('/git/ref/tags/' + tag, token=token)
    require(ref.get('ref') == 'refs/tags/' + tag and ref.get('object', {}).get('type') == 'commit'
            and ref['object'].get('sha') == REVISION, 'Published release tag does not directly identify the candidate')
    return release


def publish_results(base, source, token, expected_main, reviewed_notes_sha256, calls):
    validate_publication_inputs('publish', expected_main, reviewed_notes_sha256)
    notes = base / BUILD / 'release/release.md'
    require(sha(notes) == reviewed_notes_sha256, 'Freshly recomputed release notes differ from the reviewed SHA256')
    require(git(source, 'branch', '--show-current') == 'feat/safari-ui'
            and git(source, 'rev-parse', 'HEAD') == git(source, 'rev-parse', 'origin/feat/safari-ui') == REVISION,
            'Publication source branch or tracking revision differs')
    source_bindings(source)
    validate_homepage_binding(read(base / 'candidate-binding.json'), CONFIG)
    helper_spec = importlib.util.spec_from_file_location('cloud_publication_api', base / 'rab_cloud.py')
    helper = importlib.util.module_from_spec(helper_spec)
    helper_spec.loader.exec_module(helper)
    query = helper.api
    require(query('/git/ref/heads/main', token=token)['object']['sha'] == expected_main,
            'Main advanced beyond the reviewed homepage base; no publication was attempted')
    package = read(base / BUILD / 'package-check.json')
    version = package['build']['version']
    tag = 'v' + version
    latest = query('/releases/latest', token=token)
    require(latest['tag_name'] in (CONFIG['previous_release'], tag), 'A different formal release became latest')
    state_path = base / BUILD / 'release/publication-state.json'
    state = {'mode': 'publish', 'result': 'IN_PROGRESS', 'revision': REVISION, 'version': version,
             'expectedMain': expected_main, 'reviewedNotesSha256': reviewed_notes_sha256,
             'recomputedNotesSha256': sha(notes), 'releaseStage': 'not-started', 'homepageStage': 'not-started'}
    write(state_path, state)
    if latest['tag_name'] == tag:
        checked_release(query, token, tag, latest['id'])
        state['releaseAction'] = 'resumed-existing-release'
        state['releaseStage'] = 'existing-release-identity-verified'
        write(state_path, state)
    else:
        state['releaseAction'] = 'published-new-release'
        execute(base, source, token, 'publish-motion.py', [BUILD, RERUN, 'draft'], calls)
        state['releaseStage'] = 'draft-and-assets-verified'
        write(state_path, state)
        execute(base, source, token, 'publish-motion.py', [BUILD, RERUN, 'publish'], calls)
        state['releaseStage'] = 'published'
        write(state_path, state)
    # The original publisher recomputes gates and validates notes, all assets
    # and anonymous downloaded bytes even when resuming an existing release.
    execute(base, source, token, 'publish-motion.py', [BUILD, RERUN, 'download'], calls)
    release = checked_release(query, token, tag)
    public_files = []
    # Preserve the publisher byte-for-byte. Its Windows-looking Path is a
    # relative C: directory on this Linux hosted runner, contained under BASE.
    require(os.name == 'posix', 'Publication download adaptation is for the Linux hosted runner')
    public_directory = base / 'C:/Users/Administrator/Downloads'
    require(public_directory.resolve().is_relative_to(base.resolve()), 'Public download directory escaped evidence workspace')
    for key, suffix in (('build', 'release'), ('arm64', 'arm64-release')):
        apk_name = f'Rab-{version}-{suffix}.apk'
        for name in (apk_name, apk_name + '.sha256'):
            downloaded = public_directory / name
            original = base / BUILD / 'release' / name
            asset, = [item for item in release['assets'] if item['name'] == name]
            require(downloaded.is_file() and not downloaded.is_symlink()
                    and downloaded.stat().st_size == original.stat().st_size == asset['size']
                    and sha(downloaded) == sha(original) == asset['digest'].removeprefix('sha256:'),
                    'Anonymous downloaded release asset differs: ' + name)
            if name == apk_name:
                require(sha(downloaded) == package[key]['sha256'], 'Anonymous APK does not match the verified package')
            public_files.append({'name': name, 'bytes': downloaded.stat().st_size, 'sha256': sha(downloaded),
                                 'publicUrl': asset['browser_download_url']})
    receipt = {'schema': 1, 'result': 'PASS', 'anonymousDownload': True, 'revision': REVISION,
               'version': version, 'releaseId': release['id'], 'releaseUrl': release['html_url'],
               'tag': tag, 'notesSha256': reviewed_notes_sha256, 'releaseAction': state['releaseAction'],
               'files': public_files, 'publisherSha256': sha(base / 'publish-motion.py')}
    write(base / BUILD / 'release/public-download-check.json', receipt)
    state['releaseStage'] = 'anonymous-download-verified'
    state['releaseId'] = release['id']
    state['releaseUrl'] = release['html_url']
    write(state_path, state)
    for action in ('prepare', 'apply', 'verify'):
        execute(base, source, token, 'sync-motion-homepage.py', [BUILD, RERUN, expected_main, action],
                calls, homepage_token=True)
        state['homepageStage'] = action + '-passed'
        write(state_path, state)
    homepage = read(base / BUILD / 'homepage-motion/verified.json')
    require(homepage['revision'] == REVISION and homepage['version'] == version
            and re.fullmatch(r'[a-f0-9]{40}', homepage['main']), 'Verified homepage identity differs')
    require(query('/git/ref/heads/main', token=token)['object']['sha'] == homepage['main'], 'Main changed after homepage verification')
    checked_release(query, token, tag, release['id'])
    state['result'] = 'PASS'
    state['homepageMain'] = homepage['main']
    state['homepageTree'] = homepage['tree']
    write(state_path, state)
    return state


def export_outputs(base, source, output, bundle_manifest, full_artifacts, calls, mode, publication=None):
    require(not output.exists(), 'Export directory already exists; refusing to mix results')
    output.mkdir(parents=True)
    entries, exported_bytes = [], 0

    def export(relative, raw, provenance):
        nonlocal exported_bytes
        safe_member(relative)
        exported_bytes += len(raw)
        require(exported_bytes <= MAX_EXPORT_BYTES, 'Review evidence exceeds the explicit 80 MiB export budget')
        destination = output / relative
        require(not destination.exists(), 'Duplicate exported path')
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(raw)
        entries.append({'path': relative, 'bytes': len(raw), 'sha256': hashlib.sha256(raw).hexdigest(), **provenance})

    for run_id in (BUILD, RERUN):
        root = base / run_id
        report_names = list(REPORT_NAMES)
        if run_id == BUILD:
            report_names += ['package-check.json', 'vault-upgrade-verified.json', 'release/release.md',
                             'alignment-build-verified.json', 'alignment-arm64-verified.json', 'alignment-test-verified.json']
            if mode == 'publish':
                report_names += [relative for relative in ('release/public-download-check.json', 'release/publication-state.json')
                                 if (root / relative).is_file()]
        for relative in report_names:
            path = root / relative
            require(path.is_file(), 'Required final report absent: ' + relative)
            export('runs/' + run_id + '/' + relative, path.read_bytes(), {'run': int(run_id), 'kind': 'recomputed-report'})
        for record in read(root / 'artifacts.json'):
            if not record['name'].startswith('m0-test-results-api'):
                continue
            api = re.search(r'api(29|35|36)_', record['name'])[1]
            with zipfile.ZipFile(root / (record['name'] + '.zip')) as archive:
                selected = [item for item in archive.infolist() if not item.is_dir() and selected_member(item.filename)]
                require(len(selected) == len({item.filename for item in selected}), 'Duplicate selected member')
                if api == '35':
                    names = {item.filename for item in selected}
                    require({'device-info/motion-40-other-0' + str(n) + '.png' for n in range(4)} <= names, 'Four footer screenshots absent')
                    if run_id == BUILD:
                        require({'device-info/' + name for name, _ in README_SHOTS} <= names, 'README screenshots absent')
                        for family in ('65', '69', '70', '71'):
                            require(any(name.startswith('device-info/motion-' + family + '-') and name.endswith('.png') for name in names), 'Required motion family absent: ' + family)
                for item in selected:
                    raw = archive.read(item)  # ZipFile verifies each entry CRC on read.
                    provenance = {'run': int(run_id), 'api': int(api), 'revision': REVISION,
                                  'artifactId': record['id'], 'artifactName': record['name'],
                                  'artifactSha256': record['digest'].removeprefix('sha256:'),
                                  'sourceMember': item.filename, 'sourceCrc32': f'{item.CRC:08x}',
                                  'sourceBytes': item.file_size, 'kind': 'raw-validated-artifact-member'}
                    export('runs/' + run_id + '/api' + api + '/' + item.filename, raw, provenance)
                    if run_id == BUILD and api == '35':
                        for original, alias in README_SHOTS:
                            if item.filename == 'device-info/' + original:
                                export('readme/' + alias, raw, provenance)
        if run_id == BUILD and mode == 'publish':
            homepage_directory = root / 'homepage-motion'
            if homepage_directory.is_dir():
                for path in sorted(homepage_directory.rglob('*')):
                    if path.is_file():
                        require(not path.is_symlink(), 'Homepage export contains a symlink')
                        relative = path.relative_to(root).as_posix()
                        export('runs/' + run_id + '/' + relative, path.read_bytes(),
                               {'run': int(run_id), 'kind': 'homepage-plan-payload-or-verification'})
    # Export exact validator sources and source bindings; no APK or artifact ZIP.
    for name in ALL_SCRIPTS:
        export('validators/' + name, (base / name).read_bytes(),
               {'kind': ('release-gate-source' if name == 'prepare-motion-release.py' else 'unchanged-gate-source')
                if name in VALIDATORS else 'publication-or-homepage-source'})
    for name in HOMEPAGE_DATA_FILES:
        export('validators/' + name, (base / name).read_bytes(), {'kind': 'reviewed-homepage-data-binding'})
    export('candidate-config.json', (Path(__file__).resolve().parent / 'candidate-config.json').read_bytes(),
           {'kind': 'reviewed-candidate-identity'})
    source_hashes = source_bindings(source)
    acceptance = [read(base / run_id / 'acceptance-rab.json') for run_id in (BUILD, RERUN)]
    result = 'PASS' if mode == 'verify' or (publication and publication.get('result') == 'PASS') else 'GATES_PASS_PUBLICATION_INCOMPLETE'
    summary = {'schema': 2, 'result': result, 'mode': mode, 'repository': REPOSITORY, 'revision': REVISION,
               'candidateConfigSha256': CONFIG_SHA256, 'candidateConfig': CONFIG,
               'buildRun': int(BUILD), 'rerun': int(RERUN), 'version': read(base / BUILD / 'package-check.json')['build']['version'],
               'tests': {str(item['run']): item['tests'] for item in acceptance},
               'instrumentedTestExecutions': sum(item['tests'] for item in acceptance),
               'fullArtifactVerification': full_artifacts, 'validatorCalls': calls,
               'bundleHashes': bundle_manifest, 'sourceHashes': source_hashes,
               'originalGateScriptHashes': {name: sha(base / name) for name in VALIDATORS},
               'publicationScriptHashes': {name: sha(base / name) for name in PUBLICATION_SCRIPTS},
               'publicationDataHashes': {name: sha(base / name) for name in HOMEPAGE_DATA_FILES},
               'notesSha256': sha(base / BUILD / 'release/release.md'), 'publication': publication,
               'toolingRevision': os.environ.get('GITHUB_SHA'), 'auditRunId': os.environ.get('GITHUB_RUN_ID'),
               'auditRunAttempt': os.environ.get('GITHUB_RUN_ATTEMPT'),
               'pathAdaptation': {'module': 'rab_safari_tests', 'attribute': 'REPO',
                                  'value': 'evidence/rust-android-browser',
                                  'reason': 'Original module contains a Windows-only absolute checkout path; only this path is rebound.'},
               'limits': ['No application build or emulator execution occurs in this audit.',
                          'Complete original ZIP digests are checked on the GitHub runner; original ZIPs and APKs are excluded from this export.',
                          'Screenshots require human visual review; controlled-clock x86_64 evidence makes no ARM64 physical-device FPS claim.',
                          'Verify mode writes no release or repository content; publish mode performs the explicitly requested release and documentation publication only after full fresh validation and reviewed note-hash matching.'],
               'exportedBytesBeforeManifest': exported_bytes, 'exportedFileCount': len(entries)}
    write(output / 'summary.json', summary)
    write(output / 'export-manifest.json', {'schema': 1, 'revision': REVISION, 'candidateConfigSha256': CONFIG_SHA256, 'entries': entries,
                                           'summarySha256': sha(output / 'summary.json')})
    print(result + ': all required release gates recomputed; exported', len(entries), 'files and', exported_bytes, 'bytes', flush=True)
    summary_path = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary_path:
        with Path(summary_path).open('a', encoding='utf8') as stream:
            stream.write('Rab ' + VERSION + ' ' + mode + ' ' + result + '\n\n')
            stream.write(f'Revision `{REVISION}`; {summary["instrumentedTestExecutions"]} instrumented test executions.\n\n')
            stream.write('Both runs were fully downloaded and SHA256 checked on this runner. All existing package, vault, source-execution, chrome, landing and release-note gates passed.\n\n')
            stream.write(f'Download `{ARTIFACT_NAME}` for reports, raw motion CSVs, selected screenshot sequences and six README screenshots.\n\n')
            if mode == 'verify':
                stream.write('Human visual review remains required. Verify mode did not publish a release or update the homepage.\n')
            elif publication and publication.get('result') == 'PASS':
                stream.write('Formal release and anonymous asset downloads verified: ' + publication['releaseUrl'] + '\n\n')
                stream.write('Homepage and About verified at main `' + publication['homepageMain'] + '`.\n')
            else:
                stream.write('Full original gates passed; publication is incomplete. Inspect publication-state.json before resuming.\n')


def audit(workspace, mode, expected_main, reviewed_notes_sha256, expected_config_sha256, expected_tooling_sha):
    validate_publication_inputs(mode, expected_main, reviewed_notes_sha256)
    bundle = Path(__file__).resolve().parent
    config, config_sha256 = load_candidate(bundle / 'candidate-config.json', expected_config_sha256 or None)
    bind_candidate(config, config_sha256)
    require(isinstance(expected_tooling_sha, str) and re.fullmatch(r'[a-f0-9]{40}', expected_tooling_sha)
            and os.environ.get('GITHUB_SHA') == expected_tooling_sha, 'Workflow tooling commit differs from immutable install receipt')
    require(__debug__, 'Assertions must remain enabled')
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('GITHUB_REPOSITORY') == REPOSITORY, 'Run only in the authorized repository Actions environment')
    require(os.environ.get('GITHUB_REF') == 'refs/heads/' + TOOL_BRANCH, 'Use the isolated tooling branch')
    token = os.environ.get('GITHUB_TOKEN', '')
    require(token and '\n' not in token and '\r' not in token, 'GITHUB_TOKEN is absent or malformed')
    require(not os.environ.get('PYTHONOPTIMIZE'), 'Python optimization would disable original assertions')
    workspace = workspace.resolve()
    bundle_manifest = validate_bundle(bundle)
    installed_workflow = workspace / 'tooling/.github/workflows/emulator-rerun.yml'
    require(installed_workflow.is_file() and sha(installed_workflow) == bundle_manifest['workflowSha256'], 'Installed audit workflow differs from the reviewed copy')
    source = workspace / 'evidence/rust-android-browser'
    require(git(source, 'rev-parse', 'HEAD') == REVISION, 'Candidate source checkout HEAD differs')
    require(git(source, 'branch', '--show-current') == 'feat/safari-ui'
            and git(source, 'rev-parse', 'origin/feat/safari-ui') == REVISION, 'Candidate checkout branch or tracking revision differs')
    require(git(source, 'rev-parse', '--is-shallow-repository') == 'false', 'Full Git source history is required')
    require(git(source, 'status', '--porcelain') == '', 'Candidate checkout must be clean')
    source_bindings(source)
    output_file = os.environ.get('GITHUB_OUTPUT')
    if output_file:
        with Path(output_file).open('a', encoding='utf8') as stream:
            stream.write('artifact_name=' + ARTIFACT_NAME + chr(10))
    base = workspace / 'evidence/artifacts/safari-motion/rab'
    require(not base.exists(), 'Evidence directory already exists; use a fresh Actions runner')
    base.mkdir(parents=True)
    for name in ALL_SCRIPTS + HOMEPAGE_DATA_FILES:
        shutil.copyfile(bundle / 'validators' / name, base / name)
    fixture = read(bundle / 'baseline-prior.json')
    require(set(fixture) == {'prior', 'provenance'} and fixture['provenance']['source'] == '52965307987/package-check.json', 'Baseline provenance differs')
    write(base / '52965307987/package-check.json', fixture)
    calls = []
    # All original validators run under plain Python with assertions enabled.
    for run_id in (BUILD, RERUN):
        selections = [value for artifact_id in ARTIFACTS[run_id] for value in ('--select-artifact', str(artifact_id))]
        execute(base, source, token, 'acquire-artifacts.py', [run_id, REVISION, '--token-stdin', *selections, '--total-seconds', '3600'], calls)
    full_artifacts = verify_artifacts(base, BUILD) + verify_artifacts(base, RERUN)
    execute(base, source, token, 'verify-motion-package.py', [BUILD, REVISION], calls)
    # Both IDs must be in one call: original validator uses its first ID as
    # the animated run and shares its verified package with the no-animation run.
    execute(base, source, token, 'verify-vault-results.py', [BUILD, RERUN], calls, bootstrap=True)
    require(read(base / BUILD / 'package-check.json')['build']['version'] == VERSION, 'Verified APK version differs from candidate configuration')
    safari_spec = importlib.util.spec_from_file_location('configured_safari_source', base / 'rab_safari_tests.py')
    safari = importlib.util.module_from_spec(safari_spec)
    safari_spec.loader.exec_module(safari)
    safari.REPO = source
    contract = safari.source_contract(REVISION)
    require(contract['expectedCount'] == CONFIG['review']['expected_safari_ui_test_count']
            and CONFIG['review']['handoff_regression_test'] in contract['methods'], 'New handoff regression is not in the bound source contract')
    execute(base, source, token, 'rab_upgrade_evidence.py', [BUILD], calls)
    for run_id in (BUILD, RERUN):
        execute(base, source, token, 'check-overview-chrome.py', [run_id, '--require-other-card'], calls)
        execute(base, source, token, 'check-portrait-landing.py', [run_id, REVISION], calls)
    execute(base, source, token, 'prepare-motion-release.py', [BUILD, RERUN, REVISION], calls)
    require(git(source, 'status', '--porcelain') == '', 'Validation unexpectedly modified candidate source')
    publication = None
    if mode == 'publish':
        try:
            publication = publish_results(base, source, token, expected_main, reviewed_notes_sha256, calls)
        except Exception as error:
            state_path = base / BUILD / 'release/publication-state.json'
            publication = read(state_path) if state_path.is_file() else {'mode': 'publish', 'releaseStage': 'not-started', 'homepageStage': 'not-started'}
            publication.update(result='INCOMPLETE', failureType=type(error).__name__)
            write(state_path, publication)
            export_outputs(base, source, workspace / 'audit-export', bundle_manifest, full_artifacts, calls, mode, publication)
            raise
    require(git(source, 'status', '--porcelain') == '', 'Publication unexpectedly modified candidate source')
    export_outputs(base, source, workspace / 'audit-export', bundle_manifest, full_artifacts, calls, mode, publication)


def self_test():
    checks = 0
    def good(value):
        nonlocal checks
        require(value, 'Self-test failed')
        checks += 1
    def bad(action):
        nonlocal checks
        try:
            action()
        except ValueError:
            checks += 1
            return
        raise AssertionError('Unsafe fixture accepted')
    for name in ('device-info/motion-40-other-02.png', 'device-info/motion-65-tab.png',
                 'device-info/motion-69-reference-section-pressed.png',
                 'device-info/motion-70-reference-pinch-held.png', 'device-info/motion-71-card-parked.png',
                 'device-info/motion-overview-reversal.csv', 'instrument-SafariUiTest.log',
                 'instrument-SafariUiTest-runner.txt', 'suite-summary.json'):
        good(selected_member(name))
    for original, _ in README_SHOTS:
        good(selected_member('device-info/' + original))
    for name in ('device-info/address-ime-handoff.txt', 'device-info/address-ime-handoff-failure.json',
                 'device-info/address-back-edit.txt', 'device-info/address-back-edit-trace.txt',
                 'device-info/web-keyboard.txt', 'device-info/keyboard-insets.txt', 'device-info/address-press.txt'):
        good(selected_member(name))
    for suffix in ('logcat', 'windows', 'exit'):
        good(selected_member('failure-SafariUiTest_startControlsStayPinnedWhileThePageScrollsAndTheEditorExpands-' + suffix + '.txt'))
    for name in ('m0-apks.zip', 'android-app-release.apk', 'device-info/welcome-12-replay-0160.png', 'reference.mp4',
                 'device-info/address-ime-handoff-failure.mp4', 'failure-OtherTest-logcat.txt',
                 'failure-SafariUiTest_startControlsStayPinnedWhileThePageScrollsAndTheEditorExpands-logcat.png'):
        good(not selected_member(name))
    for name in ('../x.png', '/x.png', 'a/../x.png', 'a//x.png', 'a\\x.png', 'C:/x.png'):
        bad(lambda name=name: safe_member(name))
    good(CONFIG is None and not ARTIFACTS and REVISION is None)
    config_fixture = {'status': 'bound', 'version': '0.2.125', 'revision': 'a' * 40,
                      'build': {'run_id': 1, 'run_number': 125}, 'rerun': {'run_id': 2}}
    binding_fixture = {'status': 'bound', 'run_number': 125, 'version': '0.2.125',
                       'revision': 'a' * 40, 'build_run': '1', 'rerun': '2'}
    good(validate_homepage_binding(binding_fixture, config_fixture) is None)
    for key, value in (('status', 'pending'), ('run_number', 124), ('version', '0.2.124'),
                       ('revision', 'f' * 40), ('build_run', '3'), ('rerun', None), ('extra', True)):
        bad(lambda key=key, value=value: validate_homepage_binding({**binding_fixture, key: value}, config_fixture))
    pending_fixture = {**config_fixture, 'status': 'pending', 'rerun': {'run_id': None}}
    good(validate_homepage_binding({**binding_fixture, 'status': 'pending', 'rerun': None}, pending_fixture) is None)
    validate_publication_inputs('verify', '', '')
    validate_publication_inputs('publish', 'a' * 40, 'b' * 64)
    checks += 2
    for mode, main_sha, note_sha in (('other', '', ''), ('publish', '', 'b' * 64),
                                     ('publish', 'a' * 39, 'b' * 64), ('publish', 'A' * 40, 'b' * 64),
                                     ('publish', 'a' * 40, ''), ('publish', 'a' * 40, 'b' * 63),
                                     ('publish', 'a' * 40, 'B' * 64), ('publish', 'a' * 40 + '\n', 'b' * 64)):
        bad(lambda mode=mode, main_sha=main_sha, note_sha=note_sha: validate_publication_inputs(mode, main_sha, note_sha))
    release_fixture = {'id': 1, 'tag_name': 'v0.2.123', 'target_commitish': REVISION, 'draft': False, 'prerelease': False}
    tag_fixture = {'ref': 'refs/tags/v0.2.123', 'object': {'type': 'commit', 'sha': REVISION}}
    def fake_api(path, token):
        require(token == 'in-memory-fixture', 'Wrong fixture credential')
        return release_fixture if path == '/releases/latest' else tag_fixture
    good(checked_release(fake_api, 'in-memory-fixture', 'v0.2.123', 1) == release_fixture)
    bad(lambda: checked_release(fake_api, 'in-memory-fixture', 'v0.2.123', 2))
    tag_fixture['object']['sha'] = 'f' * 40
    bad(lambda: checked_release(fake_api, 'in-memory-fixture', 'v0.2.123', 1))
    tag_fixture['object'] = {'type': 'tag', 'sha': REVISION}
    bad(lambda: checked_release(fake_api, 'in-memory-fixture', 'v0.2.123', 1))
    # A changed fresh note hash or wrong source branch must stop before the
    # helper module is imported or any network/publication operation starts.
    from unittest.mock import patch
    with patch.dict(globals(), {'BUILD': '1', 'sha': lambda path: 'c' * 64}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    with patch.dict(globals(), {'BUILD': '1', 'sha': lambda path: 'b' * 64, 'git': lambda *args: 'main'}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    def branch_fixture(source, *args):
        return 'feat/safari-ui' if args == ('branch', '--show-current') else 'a' * 40
    def source_refusal(source):
        raise ValueError('in-memory mismatched source fixture')
    with patch.dict(globals(), {'BUILD': '1', 'REVISION': 'a' * 40, 'sha': lambda path: 'b' * 64,
                               'git': branch_fixture, 'source_bindings': source_refusal}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    with patch.dict(globals(), {'BUILD': '1', 'REVISION': 'a' * 40, 'CONFIG': config_fixture,
                               'sha': lambda path: 'b' * 64, 'git': branch_fixture,
                               'source_bindings': lambda source: {}, 'read': lambda path: {}}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    from types import SimpleNamespace
    raw = b'in-memory source blob\n'
    blob = hashlib.sha1(b'blob ' + str(len(raw)).encode('ascii') + bytes((0,)) + raw).hexdigest()
    with patch.dict(globals(), {'REVISION': 'a' * 40, 'git': lambda *args: blob}), \
            patch.object(subprocess, 'run', return_value=SimpleNamespace(stdout=raw)), \
            patch.object(Path, 'read_bytes', return_value=raw):
        bindings = source_bindings(Path('unused'))
        app_link = 'android-app/src/androidTest/java/dev/m0browser/test/AppLinkTest.kt'
        good(len(bindings) == 11 and app_link in bindings)
        with patch.object(Path, 'read_bytes',
                          lambda path: b'different AppLink source' if path.as_posix().endswith(app_link) else raw):
            bad(lambda: source_bindings(Path('unused')))
        with patch.object(Path, 'read_bytes', return_value=b'different source'):
            bad(lambda: source_bindings(Path('unused')))
        with patch.dict(globals(), {'git': lambda *args: 'f' * 40}):
            bad(lambda: source_bindings(Path('unused')))
    compile(BOOTSTRAP, '<bootstrap>', 'exec')
    checks += 1
    print('PASS', checks, 'offline audit orchestration and export-policy checks; no network, credential or filesystem writes.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--workspace', type=Path)
    parser.add_argument('--mode', choices=('verify', 'publish'), default='verify')
    parser.add_argument('--expected-main', default='')
    parser.add_argument('--reviewed-notes-sha256', default='')
    parser.add_argument('--expected-config-sha256', default='')
    parser.add_argument('--expected-tooling-sha', default='')
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    if args.self_test:
        require(args.workspace is None and args.mode == 'verify' and not args.expected_main
                and not args.reviewed_notes_sha256 and not args.expected_config_sha256 and not args.expected_tooling_sha, '--self-test does not take candidate or publication arguments')
        self_test()
    else:
        require(args.workspace is not None, 'Supply the GitHub Actions workspace')
        audit(args.workspace, args.mode, args.expected_main, args.reviewed_notes_sha256, args.expected_config_sha256, args.expected_tooling_sha)
