"""Verify an already acquired Rab APK artifact without downloading tools or APKs.

Signature validity comes from bound successful GitHub apksigner steps. Local
standard-library parsing checks certificate fingerprints and manifest identity;
it is deliberately not described as local cryptographic signature verification.
"""
from pathlib import Path
from datetime import datetime
import argparse
import hashlib
import json
import re
import struct
import subprocess
import sys
import zipfile

if not __debug__:
    raise RuntimeError('APK validation helpers require Python assertions to be enabled.')

BASE = Path(__file__).resolve().parent
REPO = BASE.parents[2] / 'rust-android-browser'
CERT = '4733acb721a44b28029cadd6dfafb26e8d98f8930136ab95eb0cecb28a498609'
PRIOR_SHA = 'a90860fefa49e5ed93a7faff792b8a5044bd63a753da6dfbbc0eb7bf79003240'
BRANCH = 'feat/safari-ui'
REPOSITORY = 'Ruobai-GIT/Rab'
REPOSITORY_ID = 1509667314
HELPERS = ('check_alignment.py', 'make_abi_apk.py', 'report_apk_size.py')
SIGNING_IDS = {0x7109871a: 'v2', 0xf05368c0: 'v3', 0x1b93ad61: 'v3.1'}
REQUIRED_MEMBERS = frozenset({
    'android-app-release.apk', 'android-app-arm64-release.apk', 'android-app-release-androidTest.apk',
    'release-certs.txt', 'arm64-certs.txt', 'aapt-badging.txt',
    'alignment-release.json', 'alignment-arm64.json', 'alignment-test.json',
    'size-arm64.json', 'apk-size.json',
})
TEST_RUNNERS = frozenset({
    'androidx.test.runner.AndroidJUnitRunner',
    'dev.m0browser.test.PrivateProcessKillRunner',
    'dev.m0browser.test.Round2RealDeathRunner',
})


def require(value, message):
    if not value:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text('utf-8-sig'))


def sha(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def artifact_inventory(names):
    require(len(names) == len(set(names)), 'Duplicate artifact member')
    require(REQUIRED_MEMBERS <= set(names), 'Required APK artifact member is absent from the bound ZIP')


def lp(data, offset=0):
    require(offset >= 0 and offset + 4 <= len(data), 'Truncated length prefix')
    length = struct.unpack_from('<I', data, offset)[0]
    end = offset + 4 + length
    require(end <= len(data), 'Length-prefixed field exceeds its container')
    return data[offset + 4:end], end


def sequence(data):
    items, offset = [], 0
    while offset < len(data):
        value, offset = lp(data, offset)
        items.append(value)
    return items


def signer_certificates(value):
    signers, end = lp(value)
    require(end == len(value), 'Trailing signer data')
    result = []
    for signer in sequence(signers):
        signed, _ = lp(signer)
        _, offset = lp(signed)  # Digests; signature validity is checked in CI.
        certificates, _ = lp(signed, offset)
        chain = sequence(certificates)
        require(chain and chain[0].startswith(b'\x30'), 'Missing DER signing certificate')
        result.append(hashlib.sha256(chain[0]).hexdigest())
    require(len(result) == 1, 'Expected exactly one APK signer')
    return result


def apk_certificates(path):
    data = path.read_bytes()
    start = max(0, len(data) - 65557)
    eocd = data.rfind(b'PK\x05\x06', start)
    require(eocd >= 0 and eocd + 22 <= len(data), 'APK has no ZIP end record')
    comment = struct.unpack_from('<H', data, eocd + 20)[0]
    require(eocd + 22 + comment == len(data), 'Unexpected ZIP end record')
    cd = struct.unpack_from('<I', data, eocd + 16)[0]
    require(24 <= cd <= eocd and data[cd - 16:cd] == b'APK Sig Block 42', 'APK signing block is absent')
    size = struct.unpack_from('<Q', data, cd - 24)[0]
    begin = cd - size - 8
    require(size >= 24 and begin >= 0 and struct.unpack_from('<Q', data, begin)[0] == size,
            'APK signing block sizes differ')
    offset, result = begin + 8, {}
    while offset < cd - 24:
        require(offset + 8 <= cd - 24, 'Truncated signing-block pair')
        length = struct.unpack_from('<Q', data, offset)[0]
        require(length >= 4 and offset + 8 + length <= cd - 24, 'Invalid signing-block pair size')
        key = struct.unpack_from('<I', data, offset + 8)[0]
        if key in SIGNING_IDS:
            scheme = SIGNING_IDS[key]
            require(scheme not in result, 'Duplicate signing scheme')
            result[scheme] = signer_certificates(data[offset + 12:offset + 8 + length])
        offset += 8 + length
    require(offset == cd - 24 and result, 'APK has no supported signing scheme')
    require(all(value == [CERT] for value in result.values()), 'Actual APK signing certificate differs')
    return result


def manifest_elements(data):
    require(len(data) >= 8 and struct.unpack_from('<HHI', data) == (3, 8, len(data)),
            'Expected a complete binary AndroidManifest.xml')
    strings, elements, offset = None, [], 8
    while offset < len(data):
        require(offset + 8 <= len(data), 'Truncated XML chunk')
        kind, header, size = struct.unpack_from('<HHI', data, offset)
        require(8 <= header <= size and offset + size <= len(data), 'Invalid XML chunk')
        if kind == 1:
            require(strings is None and header >= 28, 'Unexpected XML string pool')
            count, _, flags, string_start, _ = struct.unpack_from('<IIIII', data, offset + 8)
            require(header + count * 4 <= size and string_start <= size, 'Invalid XML string offsets')
            strings = []
            for index in range(count):
                relative = struct.unpack_from('<I', data, offset + header + index * 4)[0]
                cursor = offset + string_start + relative
                limit = offset + size
                require(cursor < limit, 'XML string exceeds pool')
                if flags & 0x100:
                    def length8(pos):
                        require(pos < limit, 'Truncated UTF-8 string length')
                        first = data[pos]
                        if first & 0x80:
                            require(pos + 1 < limit, 'Truncated UTF-8 string length')
                            return ((first & 0x7f) << 8) | data[pos + 1], pos + 2
                        return first, pos + 1
                    _, cursor = length8(cursor)
                    length, cursor = length8(cursor)
                    require(cursor + length < limit and data[cursor + length] == 0, 'Invalid UTF-8 XML string')
                    strings.append(data[cursor:cursor + length].decode('utf8'))
                else:
                    require(cursor + 2 <= limit, 'Truncated UTF-16 string length')
                    length = struct.unpack_from('<H', data, cursor)[0]
                    cursor += 2
                    if length & 0x8000:
                        require(cursor + 2 <= limit, 'Truncated UTF-16 long length')
                        length = ((length & 0x7fff) << 16) | struct.unpack_from('<H', data, cursor)[0]
                        cursor += 2
                    require(cursor + length * 2 + 2 <= limit and data[cursor + length * 2:cursor + length * 2 + 2] == b'\0\0',
                            'Invalid UTF-16 XML string')
                    strings.append(data[cursor:cursor + length * 2].decode('utf-16le'))
        elif kind == 0x102:
            require(strings is not None and header >= 16 and header + 20 <= size, 'Invalid XML start element')
            extension = offset + header
            _, name, attr_start, attr_size, count = struct.unpack_from('<IIHHH', data, extension)
            require(name < len(strings) and attr_size >= 20 and attr_start + count * attr_size <= size - header,
                    'Invalid XML attributes')
            attributes = {}
            for index in range(count):
                at = extension + attr_start + index * attr_size
                _, key, raw = struct.unpack_from('<III', data, at)
                value_size, zero, value_kind, value = struct.unpack_from('<HBBI', data, at + 12)
                require(key < len(strings) and value_size == 8 and zero == 0, 'Invalid typed XML value')
                if raw != 0xffffffff:
                    require(raw < len(strings), 'Invalid raw XML string')
                    value = strings[raw]
                elif value_kind == 3:
                    require(value < len(strings), 'Invalid typed XML string')
                    value = strings[value]
                elif value_kind == 0x12:
                    value = bool(value)
                elif value_kind not in (0x10, 0x11):
                    value = {'type': value_kind, 'data': value}
                require(strings[key] not in attributes, 'Duplicate XML attribute')
                attributes[strings[key]] = value
            elements.append((strings[name], attributes))
        offset += size
    require(offset == len(data) and elements, 'XML has no elements')
    return elements


def test_identity(manifest, application, instruments):
    require(manifest.get('package') == 'dev.m0browser.test', 'Test APK package differs')
    require(application.get('testOnly') is True, 'Test APK must be testOnly')
    require(len(instruments) == len(TEST_RUNNERS)
            and {item.get('name') for item in instruments} == TEST_RUNNERS,
            'Test APK runner inventory differs or contains duplicates')
    require(all(item.get('targetPackage') == 'dev.m0browser' for item in instruments),
            'Test APK runner target differs')


def identity(path, test=False):
    with zipfile.ZipFile(path) as source:
        require(len(source.namelist()) == len(set(source.namelist())) and source.testzip() is None, 'APK ZIP is invalid')
        elements = manifest_elements(source.read('AndroidManifest.xml'))
        manifests = [attrs for name, attrs in elements if name == 'manifest']
        require(len(manifests) == 1, 'APK must have one manifest')
        result = dict(manifests[0])
        result['permissions'] = sorted(attrs['name'] for name, attrs in elements if name == 'uses-permission')
        applications = [attrs for name, attrs in elements if name == 'application']
        require(len(applications) == 1, 'APK must have one application')
        result['application'] = applications[0]
        if test:
            instruments = [attrs for name, attrs in elements if name == 'instrumentation']
            test_identity(result, applications[0], instruments)
            result['instrumentation'] = instruments
            require(not any(name.startswith('lib/') and name.endswith('.so') for name in source.namelist()),
                    'Test APK unexpectedly contains native libraries')
        else:
            require(result.get('package') == 'dev.m0browser' and applications[0].get('debuggable', False) is False,
                    'Release APK package or debuggable flag differs')
            require(any(name == 'activity' and attrs.get('name') in ('dev.m0browser.MainActivity', '.MainActivity', 'MainActivity')
                        for name, attrs in elements), 'Main activity is missing')
            require(all('FixtureAutofillService' not in str(attrs) and 'BIND_AUTOFILL_SERVICE' not in str(attrs)
                        for _, attrs in elements), 'Test autofill service leaked into release')
            dex = [entry for entry in source.infolist() if re.fullmatch(r'classes[0-9]*[.]dex', entry.filename)]
            require(dex and all(entry.compress_type == zipfile.ZIP_DEFLATED for entry in dex), 'Release DEX compression differs')
            require(all(b'FixtureAutofillService' not in source.read(entry) for entry in dex), 'Test fixture leaked into release DEX')
    return result


def zip_alignment(path):
    checked = 0
    with zipfile.ZipFile(path) as source, path.open('rb') as raw:
        for entry in source.infolist():
            if entry.is_dir() or entry.compress_type != zipfile.ZIP_STORED:
                continue
            raw.seek(entry.header_offset)
            header = raw.read(30)
            require(len(header) == 30 and header[:4] == b'PK\x03\x04', 'Invalid APK local ZIP header')
            name, extra = struct.unpack_from('<HH', header, 26)
            offset = entry.header_offset + 30 + name + extra
            require(offset % 4 == 0, 'Uncompressed APK entry is not four-byte aligned: ' + entry.filename)
            if entry.filename.startswith('lib/') and entry.filename.endswith('.so'):
                require(offset % 16384 == 0, 'Native APK entry is not 16KB aligned')
            checked += 1
    return dict(ok=True, uncompressedEntries=checked, nativePageSize=16384, otherAlignment=4)


def bound_metadata(run, jobs, artifact, run_id, revision):
    require(type(run.get('id')) is int and run['id'] == int(run_id) and run.get('head_sha') == revision
            and run.get('head_branch') == BRANCH and run.get('path') == '.github/workflows/m0.yml', 'Workflow identity differs')
    require(run.get('event') == 'workflow_dispatch' and type(run.get('run_number')) is int, 'Workflow event or version differs')
    require(all(run.get(key, {}).get('full_name') == REPOSITORY
                and type(run.get(key, {}).get('id')) is int and run[key]['id'] == REPOSITORY_ID
                for key in ('repository', 'head_repository')), 'Workflow repository differs')
    attempt = run.get('run_attempt')
    require(type(attempt) is int and attempt >= 1, 'Workflow attempt is missing or invalid')
    for job in jobs:
        require(job.get('run_id') == run['id'] and job.get('head_sha') == revision and job.get('head_branch') == BRANCH
                and type(job.get('run_attempt')) is int and job['run_attempt'] == attempt,
                'Job ownership differs')
    bound = artifact.get('workflow_run', {})
    require(artifact.get('name') == 'm0-apks' and artifact.get('expired') is False
            and bound.get('id') == run['id'] and bound.get('head_sha') == revision and bound.get('head_branch') == BRANCH,
            'Artifact ownership differs')
    require(type(bound.get('repository_id')) is int and bound['repository_id'] == REPOSITORY_ID
            and type(bound.get('head_repository_id')) is int and bound['head_repository_id'] == REPOSITORY_ID,
            'Artifact repository differs')
    build = [job for job in jobs if job.get('name') == 'build-release']
    require(len(build) == 1 and build[0].get('status') == 'completed' and build[0].get('conclusion') == 'success',
            'Release build has not succeeded')
    def utc(value):
        require(isinstance(value, str) and re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z', value),
                'Missing or invalid GitHub UTC timestamp')
        return datetime.strptime(value, '%Y-%m-%dT%H:%M:%SZ')
    require(utc(build[0].get('started_at')) <= utc(artifact.get('created_at')) <= utc(build[0].get('completed_at')),
            'Artifact creation is outside its successful build attempt')
    return build[0]


def successful_step(job, name):
    matches = [step for step in job.get('steps', []) if step.get('name') == name]
    require(len(matches) == 1 and matches[0].get('status') == 'completed' and matches[0].get('conclusion') == 'success',
            'Required cloud signature verification step has not succeeded: ' + name)
    return {'job': job['id'], 'step': matches[0]['number'], 'name': name}


def tool(script, *args):
    result = subprocess.run([sys.executable, '-B', str(REPO / 'scripts' / script), *map(str, args)],
                            capture_output=True, text=True, encoding='utf8', timeout=120)
    require(result.returncode == 0, 'Package helper failed: ' + script)
    return json.loads(result.stdout)


def bound_helper_blob(expected, actual):
    require(re.fullmatch(r'[a-f0-9]{40}', expected) and actual == expected, 'Local helper differs from the candidate revision')
    return expected


def helper_blobs(revision):
    result = {}
    for script in HELPERS:
        relative = 'scripts/' + script
        outputs = []
        for args in (['rev-parse', revision + ':' + relative], ['hash-object', '--no-filters', str(REPO / relative)]):
            process = subprocess.run(['git', '-C', str(REPO), *args], capture_output=True, text=True,
                                     encoding='utf8', timeout=15)
            require(process.returncode == 0, 'Cannot bind helper source: ' + script)
            outputs.append(process.stdout.strip())
        result[relative] = bound_helper_blob(*outputs)
    return result


def verify(run_id, revision):
    require(re.fullmatch(r'[0-9]+', run_id) and re.fullmatch(r'[a-f0-9]{40}', revision), 'Invalid run or revision')
    root = BASE / run_id
    require(root.resolve().parent == BASE.resolve() and root.is_dir() and not root.is_symlink(), 'Unsafe run directory')
    run, jobs, artifacts = [read(root / (name + '.json')) for name in ('run', 'jobs', 'artifacts')]
    matches = [item for item in artifacts if item.get('name') == 'm0-apks']
    require(len(matches) == 1, 'Expected one m0-apks artifact')
    artifact = matches[0]
    build = bound_metadata(run, jobs, artifact, run_id, revision)
    helpers = helper_blobs(revision)
    proofs = [successful_step(build, 'Verify ELF PT_LOAD, ABI e_machine, DT_NEEDED closure, 16KB ZIP alignment and signing (release + debug)'),
              successful_step(build, 'Produce signed arm64 APK and verify identical code and resources')]
    vault = [job for job in jobs if job.get('name') == 'vault-upgrade']
    require(len(vault) == 1, 'Test APK cloud signature proof is not yet available')
    proofs.append(successful_step(vault[0], 'Check the published baseline and all three APK signatures'))
    archive = root / 'm0-apks.zip'
    require(artifact['digest'] == 'sha256:' + sha(archive) and artifact['size_in_bytes'] == archive.stat().st_size,
            'Artifact archive hash or size differs')
    folder = root / 'm0-apks'
    with zipfile.ZipFile(archive) as source:
        artifact_inventory(source.namelist())
        require(source.testzip() is None, 'Artifact ZIP is invalid')
        for member in source.infolist():
            require(not member.is_dir() and '/' not in member.filename and '\\' not in member.filename,
                    'Expected a flat APK artifact')
            path = folder / member.filename
            require(path.is_file() and not path.is_symlink() and path.stat().st_size == member.file_size
                    and hashlib.sha256(source.read(member)).hexdigest() == sha(path), 'Extracted artifact differs: ' + member.filename)
    for filename in ('release-certs.txt', 'arm64-certs.txt'):
        text = (folder / filename).read_text('utf8')
        require(re.findall(r'^Signer #[0-9]+ certificate SHA-256 digest: ([a-f0-9]{64})$', text, re.M) == [CERT],
                'Bound cloud signing certificate differs: ' + filename)
    badge = (folder / 'aapt-badging.txt').read_text('utf8')
    version, code = '0.2.' + str(run['run_number']), 20000 + run['run_number']
    require(f"package: name='dev.m0browser' versionCode='{code}' versionName='{version}'" in badge
            and "application-label:'Rab'" in badge and 'application-debuggable' not in badge
            and "launchable-activity: name='dev.m0browser.MainActivity'" in badge
            and "native-code: 'arm64-v8a' 'x86_64'" in badge, 'Bound cloud badging differs')
    records, manifests, certificates, zip_checks = {}, {}, {}, {}
    variants = [('build', 'android-app-release.apk', ['arm64-v8a', 'x86_64']),
                ('arm64', 'android-app-arm64-release.apk', ['arm64-v8a']),
                ('test', 'android-app-release-androidTest.apk', [])]
    for key, filename, abis in variants:
        apk = folder / filename
        manifests[key] = identity(apk, test=key == 'test')
        certificates[key] = apk_certificates(apk)
        zip_checks[key] = zip_alignment(apk)
        if key != 'test':
            require(manifests[key].get('versionName') == version and manifests[key].get('versionCode') == code,
                    'Actual release manifest version differs')
        args = ['--allow-no-native'] if key == 'test' else [value for abi in abis for value in ('--required-abi', abi)]
        alignment = tool('check_alignment.py', '--apk', apk, *args, '--report', root / ('alignment-' + key + '-verified.json'))
        require(alignment['ok'] is True and alignment['abis_present'] == sorted(abis), 'Actual APK ABI or alignment differs')
        cloud = read(folder / ('alignment-' + ('release' if key == 'build' else key) + '.json'))
        require(cloud['ok'] is True and cloud['abis_present'] == sorted(abis), 'Bound cloud alignment differs')
        records[key] = dict(name='Rab' if key != 'test' else 'Rab instrumentation',
            package=manifests[key]['package'], version=manifests[key].get('versionName'), code=manifests[key].get('versionCode'),
            abi=abis, aligned16k=True, signer=CERT, sha256=sha(apk), size=apk.stat().st_size,
            run=run['id'], commit=revision, signatureVerification='bound-cloud-apksigner')
    records['build']['artifactDigest'] = artifact['digest']
    equivalent = tool('make_abi_apk.py', folder / variants[0][1], folder / variants[1][1], '--abi', 'arm64-v8a', '--verify-only')
    require(equivalent == read(folder / 'size-arm64.json'), 'Actual ABI equivalence report differs from cloud')
    sizes = tool('report_apk_size.py', folder / variants[0][1], folder / variants[1][1])
    require(sizes == read(folder / 'apk-size.json'), 'Actual APK size report differs from cloud')
    prior_file = BASE / '52965307987/package-check.json'
    prior = read(prior_file)['prior']
    require(prior['version'] == '0.2.85' and prior['code'] == 20085 and prior['run'] == 52472956947
            and prior['sha256'] == PRIOR_SHA and prior['size'] == 26795608 and prior['signer'] == CERT
            and prior['package'] == 'dev.m0browser', 'Previously verified baseline metadata differs')
    require(records['arm64']['size'] < records['build']['size'] < prior['size'], 'APK size order differs')
    report = dict(**records, prior=prior, sizes=sizes, signatureVerification='bound-cloud-apksigner',
        validationSources=dict(artifact=dict(id=artifact['id'], digest=artifact['digest'], bytes=artifact['size_in_bytes']),
            signatureSteps=proofs, binaryCertificateFingerprints=certificates, binaryManifests=manifests,
            localZipAlignment=zip_checks, helperGitBlobs=helpers, runAttempt=run['run_attempt'],
            artifactCreatedAt=artifact['created_at'], buildStartedAt=build['started_at'], buildCompletedAt=build['completed_at'],
            priorMetadata=dict(path=str(prior_file), sha256=sha(prior_file)), abiEquivalence=equivalent),
        limitations=['No local JDK/Android SDK is installed. Signature cryptographic validity is supplied by the exact-run successful cloud apksigner steps; local code extracts and compares signer certificates only.',
                     'The 0.2.85 APK was not downloaded again. Its fixed identity/hash/size/signer were checked against previously verified local metadata.',
                     'ELF/ZIP alignment is checked statically; this report makes no runtime emulator or physical-device claim.'])
    (root / 'package-check.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf8')
    print(json.dumps(report, indent=2))


def self_test():
    checks = 0
    def bad(callback):
        nonlocal checks
        try:
            callback()
        except (ValueError, KeyError, struct.error):
            checks += 1
            return
        raise AssertionError('Negative fixture was accepted')
    def field(value):
        return struct.pack('<I', len(value)) + value
    require(sequence(field(b'a') + field(b'bc')) == [b'a', b'bc'], 'Length sequence failed')
    checks += 1
    artifact_inventory(list(REQUIRED_MEMBERS))
    checks += 1
    # The extracted folder can still contain every old file. Only the ZIP's own
    # inventory is authoritative, so each omitted required member must fail.
    stale_extracted_members = set(REQUIRED_MEMBERS)
    for missing in REQUIRED_MEMBERS:
        truncated_archive = list(stale_extracted_members - {missing})
        bad(lambda names=truncated_archive: artifact_inventory(names))
    for value in (b'', b'\x04\0\0', b'\xff\xff\xff\xffx'):
        bad(lambda value=value: lp(value))
    bad(lambda: manifest_elements(b'<manifest/>'))
    bad(lambda: manifest_elements(struct.pack('<HHI', 3, 8, 100)))
    test_manifest = {'package': 'dev.m0browser.test'}
    test_application = {'testOnly': True}
    runners = [dict(name=name, targetPackage='dev.m0browser') for name in sorted(TEST_RUNNERS)]
    test_identity(test_manifest, test_application, runners)
    checks += 1
    bad(lambda: test_identity({'package': 'other.test'}, test_application, runners))
    bad(lambda: test_identity({}, test_application, runners))
    for application in ({}, {'testOnly': False}, {'testOnly': 1}, {'testOnly': 'true'}):
        bad(lambda application=application: test_identity(test_manifest, application, runners))
    for index in range(len(runners)):
        missing = runners[:index] + runners[index + 1:]
        bad(lambda missing=missing: test_identity(test_manifest, test_application, missing))
        wrong_target = [dict(item, targetPackage='other.app') if i == index else item for i, item in enumerate(runners)]
        bad(lambda wrong_target=wrong_target: test_identity(test_manifest, test_application, wrong_target))
        missing_target = [{key: value for key, value in item.items() if key != 'targetPackage'} if i == index else item
                          for i, item in enumerate(runners)]
        bad(lambda missing_target=missing_target: test_identity(test_manifest, test_application, missing_target))
    bad(lambda: test_identity(test_manifest, test_application, runners + [dict(name='other.Runner', targetPackage='dev.m0browser')]))
    bad(lambda: test_identity(test_manifest, test_application, runners + [runners[0]]))
    bad(lambda: test_identity(test_manifest, test_application, [runners[0], runners[0], runners[2]]))
    bad(lambda: test_identity(test_manifest, test_application, [dict(runners[0], name='other.Runner'), *runners[1:]]))
    bad(lambda: signer_certificates(field(b'')))
    signer = field(field(b'') + field(field(b'\x30test-certificate')))
    require(len(signer_certificates(field(field(signer)))) == 1, 'Signer extraction failed')
    checks += 1
    bad(lambda: signer_certificates(field(field(signer) + field(signer))))
    run = dict(id=1, head_sha='a' * 40, head_branch=BRANCH, path='.github/workflows/m0.yml', event='workflow_dispatch', run_number=1, run_attempt=1,
               repository=dict(id=REPOSITORY_ID, full_name=REPOSITORY), head_repository=dict(id=REPOSITORY_ID, full_name=REPOSITORY))
    job = dict(id=2, run_id=1, run_attempt=1, head_sha='a' * 40, head_branch=BRANCH, name='build-release', status='completed', conclusion='success',
               started_at='2027-01-01T00:00:00Z', completed_at='2027-01-01T00:01:00Z')
    artifact = dict(name='m0-apks', expired=False, created_at='2027-01-01T00:00:30Z',
                    workflow_run=dict(id=1, head_sha='a' * 40, head_branch=BRANCH,
                                      repository_id=REPOSITORY_ID, head_repository_id=REPOSITORY_ID))
    require(bound_metadata(run, [job], artifact, '1', 'a' * 40) == job, 'Metadata fixture failed')
    checks += 1
    bad(lambda: bound_metadata(dict(run, head_sha='b' * 40), [job], artifact, '1', 'a' * 40))
    bad(lambda: bound_metadata(run, [dict(job, conclusion='failure')], artifact, '1', 'a' * 40))
    bad(lambda: bound_metadata(run, [job], dict(artifact, expired=True), '1', 'a' * 40))
    bad(lambda: bound_metadata(run, [dict(job, head_sha='b' * 40)], artifact, '1', 'a' * 40))
    for key in ('repository', 'head_repository'):
        bad(lambda key=key: bound_metadata(dict(run, **{key: dict(run[key], id=1)}), [job], artifact, '1', 'a' * 40))
        bad(lambda key=key: bound_metadata(dict(run, **{key: dict(run[key], full_name='other/Rab')}), [job], artifact, '1', 'a' * 40))
    for key in ('repository_id', 'head_repository_id'):
        bad(lambda key=key: bound_metadata(run, [job], dict(artifact, workflow_run=dict(artifact['workflow_run'], **{key: 1})), '1', 'a' * 40))
    bad(lambda: bound_metadata(dict(run, run_attempt=None), [job], artifact, '1', 'a' * 40))
    bad(lambda: bound_metadata(run, [dict(job, run_attempt=2)], artifact, '1', 'a' * 40))
    bad(lambda: bound_metadata(run, [dict(job, run_attempt=None)], artifact, '1', 'a' * 40))
    for created in (None, 'invalid', '2026-12-31T23:59:59Z', '2027-01-01T00:01:01Z'):
        bad(lambda created=created: bound_metadata(run, [job], dict(artifact, created_at=created), '1', 'a' * 40))
    require(bound_helper_blob('a' * 40, 'a' * 40) == 'a' * 40, 'Helper source fixture failed')
    checks += 1
    bad(lambda: bound_helper_blob('a' * 40, 'b' * 40))
    bad(lambda: bound_helper_blob('', ''))
    bad(lambda: successful_step(dict(id=1, steps=[]), 'signatures'))
    print(f'PASS {checks} in-memory parser/negative-binding checks; no files, network, or credentials accessed.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', nargs='?')
    parser.add_argument('revision', nargs='?')
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    if args.self_test:
        require(args.run is None and args.revision is None, '--self-test takes no candidate')
        self_test()
    else:
        require(args.run is not None and args.revision is not None, 'Supply RUN and REVISION')
        verify(args.run, args.revision)
