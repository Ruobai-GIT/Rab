"""Recompute unchanged Rab gates in Actions; optionally publish reviewed results.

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

REVISION = '7248e2e17bf9050884051e9c43a9ee1b54cbb46e'
BUILD = '53224191315'
RERUN = '53225593391'
REPOSITORY = 'Ruobai-GIT/Rab'
TOOL_BRANCH = 'ci/motion-evidence-123'
VALIDATORS = (
    'acquire-artifacts.py', 'verify-motion-package.py', 'verify-vault-results.py',
    'rab_safari_tests.py', 'rab_upgrade_evidence.py', 'check-overview-chrome.py',
    'check-portrait-landing.py', 'prepare-motion-release.py', 'prepare-onboarding-release.py',
)
PUBLICATION_SCRIPTS = ('publish-motion.py', 'rab_cloud.py', 'sync-onboarding-homepage.py', 'sync-motion-homepage.py')
ALL_SCRIPTS = VALIDATORS + PUBLICATION_SCRIPTS
ARTIFACTS = {
    BUILD: {
        18438168774: ('m0-test-results-api35_x86_64_full_suite', 270194859, '0ca173ffa810c090269553074d9fb9d6ac00b74e951e2e414838d830d632379a'),
        18436826592: ('m0-test-results-api29_x86_64_no_multi_profile', 646325, 'c56167a7ac7d0335d7b0c9ae66065c4fe1f15173af3fda75a3e2d13ee4128f33'),
        18436484287: ('m0-test-results-api36_x86_64_ps16k', 828816, '432df17a92fb0a677c3863c69259e2c0d0da89c768c89824cc0354a415cd4eb8'),
        18436250779: ('m0-apks', 20429765, 'e59a443dcf4b253bf2e948568dd7d4fd1c3e8b3eb3d82d0d8e8d68565a68bbf2'),
        18435776446: ('m0-vault-upgrade', 553, 'e35fb2f3dfb938d94e8b547a4f2b76f9d7b27229de2709e5311079ed9083d131'),
    },
    RERUN: {
        18437860139: ('m0-test-results-api35_x86_64_full_suite', 39422740, '52c3ae729ca332acfa80198c90c87111c9e22f321a7449e2b96074330f30d735'),
        18436547582: ('m0-test-results-api36_x86_64_ps16k', 820700, 'c46bfbb6c397460f84f37f065afc0cde5d82f93d33a2406f04411003ac7c3198'),
        18435708022: ('m0-test-results-api29_x86_64_no_multi_profile', 644361, '72dda80c28444082c5ac542c6bf367ebb83439dbcc11d414a6c717f716c7eacc'),
    },
}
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
    if re.fullmatch(r'device-info/motion-(40|65|69|70|71)-[^/]+[.]png', name):
        return True
    if name in {'device-info/' + item[0] for item in README_SHOTS}:
        return True
    if re.fullmatch(r'instrument-[A-Za-z0-9_]+(?:-runner)?[.](?:log|txt)', name):
        return True
    return name in {
        'suite-summary.json', 'animation-scales.txt', 'upgrade.txt', 'upgrade-after.log',
        'vault-fixture.txt', 'autofill-fixture.txt', 'voice-fixture.txt', 'external-death-tests.log',
        'device-info/address-ime-handoff.txt', 'device-info/address-keyboard.txt',
    }


def git(source, *args):
    result = subprocess.run(['git', '-C', str(source), *args], check=True, capture_output=True, text=True, timeout=30)
    return result.stdout.strip()


def validate_bundle(bundle):
    manifest = read(bundle / 'bundle-manifest.json')
    require(manifest['revision'] == REVISION and manifest['repository'] == REPOSITORY, 'Bundle identity differs')
    required = {'runner.py', 'baseline-prior.json'} | {'validators/' + name for name in ALL_SCRIPTS}
    require(set(manifest['files']) == required, 'Unexpected audit bundle inventory')
    require(manifest['originalGateScripts'] == {name: manifest['files']['validators/' + name] for name in VALIDATORS}, 'Original gate script hash grouping differs')
    require(manifest['publicationScripts'] == {name: manifest['files']['validators/' + name] for name in PUBLICATION_SCRIPTS}, 'Publication script hash grouping differs')
    for relative, expected in manifest['files'].items():
        safe_member(relative)
        path = bundle / relative
        require(path.is_file() and not path.is_symlink() and sha(path) == expected, 'Audit bundle file differs: ' + relative)
    return manifest


def verify_artifacts(base, run_id):
    root = base / run_id
    info = read(root / 'run.json')
    require(info['id'] == int(run_id) and info['head_sha'] == REVISION
            and info['head_branch'] == 'feat/safari-ui' and info['conclusion'] == 'success', 'Run identity differs')
    attempt = 2 if run_id == BUILD else 1
    require(type(info['run_attempt']) is int and info['run_attempt'] == attempt, 'Selected workflow attempt differs')
    jobs = read(root / 'jobs.json')
    require(all(job['run_id'] == int(run_id) and job['head_sha'] == REVISION
                and type(job['run_attempt']) is int and job['run_attempt'] == attempt for job in jobs),
            'Workflow job ownership or attempt differs')
    api35_jobs = [job for job in jobs if job['name'].startswith('emulator-tests (api35_x86_64_full_suite,')]
    require(len(api35_jobs) == 1, 'Expected one API35 job')
    api35_job = api35_jobs[0]
    require(api35_job['status'] == 'completed' and api35_job['conclusion'] == 'success'
            and api35_job['id'] == (164840652259 if run_id == BUILD else 164826341228), 'Successful API35 job differs')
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
    require(latest['tag_name'] in ('v0.2.112', tag), 'A different formal release became latest')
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
               {'kind': 'unchanged-gate-source' if name in VALIDATORS else 'publication-or-homepage-source'})
    source_paths = ('android-app/src/androidTest/java/dev/m0browser/test/SafariUiTest.kt',
                    'android-app/src/main/java/dev/m0browser/ui/SafariAddressBar.kt',
                    'android-app/src/main/java/dev/m0browser/ui/SafariBrowser.kt',
                    'docs/audits/tab-motion.md', 'scripts/check_alignment.py',
                    'scripts/make_abi_apk.py', 'scripts/report_apk_size.py')
    source_hashes = {}
    for relative in source_paths:
        source_hashes[relative] = {'gitBlob': git(source, 'rev-parse', REVISION + ':' + relative),
                                   'workingFileSha256': sha(source / relative)}
    acceptance = [read(base / run_id / 'acceptance-rab.json') for run_id in (BUILD, RERUN)]
    result = 'PASS' if mode == 'verify' or (publication and publication.get('result') == 'PASS') else 'GATES_PASS_PUBLICATION_INCOMPLETE'
    summary = {'schema': 2, 'result': result, 'mode': mode, 'repository': REPOSITORY, 'revision': REVISION,
               'buildRun': int(BUILD), 'rerun': int(RERUN), 'version': read(base / BUILD / 'package-check.json')['build']['version'],
               'tests': {str(item['run']): item['tests'] for item in acceptance},
               'instrumentedTestExecutions': sum(item['tests'] for item in acceptance),
               'fullArtifactVerification': full_artifacts, 'validatorCalls': calls,
               'bundleHashes': bundle_manifest, 'sourceHashes': source_hashes,
               'originalGateScriptHashes': {name: sha(base / name) for name in VALIDATORS},
               'publicationScriptHashes': {name: sha(base / name) for name in PUBLICATION_SCRIPTS},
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
    write(output / 'export-manifest.json', {'schema': 1, 'revision': REVISION, 'entries': entries,
                                           'summarySha256': sha(output / 'summary.json')})
    print(result + ': all unchanged release gates recomputed; exported', len(entries), 'files and', exported_bytes, 'bytes', flush=True)
    summary_path = os.environ.get('GITHUB_STEP_SUMMARY')
    if summary_path:
        with Path(summary_path).open('a', encoding='utf8') as stream:
            stream.write('Rab 0.2.123 ' + mode + ' ' + result + '\n\n')
            stream.write(f'Revision `{REVISION}`; {summary["instrumentedTestExecutions"]} instrumented test executions.\n\n')
            stream.write('Both runs were fully downloaded and SHA256 checked on this runner. All existing package, vault, source-execution, chrome, landing and release-note gates passed.\n\n')
            stream.write('Download `rab-motion-123-audit` for reports, raw motion CSVs, selected screenshot sequences and six README screenshots.\n\n')
            if mode == 'verify':
                stream.write('Human visual review remains required. Verify mode did not publish a release or update the homepage.\n')
            elif publication and publication.get('result') == 'PASS':
                stream.write('Formal release and anonymous asset downloads verified: ' + publication['releaseUrl'] + '\n\n')
                stream.write('Homepage and About verified at main `' + publication['homepageMain'] + '`.\n')
            else:
                stream.write('Full original gates passed; publication is incomplete. Inspect publication-state.json before resuming.\n')


def audit(workspace, mode, expected_main, reviewed_notes_sha256):
    validate_publication_inputs(mode, expected_main, reviewed_notes_sha256)
    require(__debug__, 'Assertions must remain enabled')
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('GITHUB_REPOSITORY') == REPOSITORY, 'Run only in the authorized repository Actions environment')
    require(os.environ.get('GITHUB_REF') == 'refs/heads/' + TOOL_BRANCH, 'Use the isolated tooling branch')
    token = os.environ.get('GITHUB_TOKEN', '')
    require(token and '\n' not in token and '\r' not in token, 'GITHUB_TOKEN is absent or malformed')
    require(not os.environ.get('PYTHONOPTIMIZE'), 'Python optimization would disable original assertions')
    workspace = workspace.resolve()
    bundle = Path(__file__).resolve().parent
    bundle_manifest = validate_bundle(bundle)
    installed_workflow = workspace / 'tooling/.github/workflows/emulator-rerun.yml'
    require(installed_workflow.is_file() and sha(installed_workflow) == bundle_manifest['workflowSha256'], 'Installed audit workflow differs from the reviewed copy')
    source = workspace / 'evidence/rust-android-browser'
    require(git(source, 'rev-parse', 'HEAD') == REVISION, 'Candidate source checkout HEAD differs')
    require(git(source, 'branch', '--show-current') == 'feat/safari-ui'
            and git(source, 'rev-parse', 'origin/feat/safari-ui') == REVISION, 'Candidate checkout branch or tracking revision differs')
    require(git(source, 'rev-parse', '--is-shallow-repository') == 'false', 'Full Git source history is required')
    require(git(source, 'status', '--porcelain') == '', 'Candidate checkout must be clean')
    base = workspace / 'evidence/artifacts/safari-motion/rab'
    require(not base.exists(), 'Evidence directory already exists; use a fresh Actions runner')
    base.mkdir(parents=True)
    for name in ALL_SCRIPTS:
        shutil.copyfile(bundle / 'validators' / name, base / name)
    fixture = read(bundle / 'baseline-prior.json')
    require(set(fixture) == {'prior', 'provenance'} and fixture['provenance']['source'] == '52965307987/package-check.json', 'Baseline provenance differs')
    write(base / '52965307987/package-check.json', fixture)
    calls = []
    # All original validators run under plain Python with assertions enabled.
    execute(base, source, token, 'acquire-artifacts.py', [BUILD, REVISION, '--token-stdin', '--select-artifact', '18438168774', '--total-seconds', '3600'], calls)
    execute(base, source, token, 'acquire-artifacts.py', [RERUN, REVISION, '--token-stdin', '--total-seconds', '3600'], calls)
    full_artifacts = verify_artifacts(base, BUILD) + verify_artifacts(base, RERUN)
    execute(base, source, token, 'verify-motion-package.py', [BUILD, REVISION], calls)
    # Both IDs must be in one call: original validator uses its first ID as
    # the animated run and shares its verified package with the no-animation run.
    execute(base, source, token, 'verify-vault-results.py', [BUILD, RERUN], calls, bootstrap=True)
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
    for name in ('m0-apks.zip', 'android-app-release.apk', 'device-info/welcome-12-replay-0160.png', 'reference.mp4'):
        good(not selected_member(name))
    for name in ('../x.png', '/x.png', 'a/../x.png', 'a//x.png', 'a\\x.png', 'C:/x.png'):
        bad(lambda name=name: safe_member(name))
    good(len(ARTIFACTS[BUILD]) == 5 and len(ARTIFACTS[RERUN]) == 3)
    good(18435703927 not in ARTIFACTS[BUILD])
    good(ARTIFACTS[BUILD][18438168774][2] == '0ca173ffa810c090269553074d9fb9d6ac00b74e951e2e414838d830d632379a')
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
    with patch.dict(globals(), {'sha': lambda path: 'c' * 64}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    with patch.dict(globals(), {'sha': lambda path: 'b' * 64, 'git': lambda *args: 'main'}):
        bad(lambda: publish_results(Path('unused'), Path('unused-source'), 'in-memory-fixture', 'a' * 40, 'b' * 64, []))
    compile(BOOTSTRAP, '<bootstrap>', 'exec')
    checks += 1
    print('PASS', checks, 'offline audit orchestration and export-policy checks; no network, credential or filesystem writes.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--workspace', type=Path)
    parser.add_argument('--mode', choices=('verify', 'publish'), default='verify')
    parser.add_argument('--expected-main', default='')
    parser.add_argument('--reviewed-notes-sha256', default='')
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    if args.self_test:
        require(args.workspace is None and args.mode == 'verify' and not args.expected_main
                and not args.reviewed_notes_sha256, '--self-test does not take candidate or publication arguments')
        self_test()
    else:
        require(args.workspace is not None, 'Supply the GitHub Actions workspace')
        audit(args.workspace, args.mode, args.expected_main, args.reviewed_notes_sha256)
