"""Publish a verified GitHub build and both signed APK variants."""
from pathlib import Path
import hashlib, json, re, shutil, subprocess, sys, tempfile, time
import importlib.util
import urllib.request as request, urllib.error, urllib.parse
if not __debug__:
    raise RuntimeError('Release verification requires Python assertions. Disable optimized mode.')

base = Path(__file__).resolve().parent
repo = base.parents[2] / 'rust-android-browser'
run, rerun, command = sys.argv[1:4]
assert run.isdigit() and rerun.isdigit() and command in ('draft', 'publish', 'download', 'about')
root = base / run
read = lambda p: json.loads(p.read_text('utf-8-sig'))
package = read(root / 'package-check.json')
build = package['build']
version, revision = build['version'], build['commit']
assert re.fullmatch(r'0[.]2[.][0-9]+', version)
motion_spec = importlib.util.spec_from_file_location('motion_release_evidence', base / 'prepare-motion-release.py')
motion = importlib.util.module_from_spec(motion_spec)
motion_spec.loader.exec_module(motion)
motion.verify_release_candidate(run, revision)
git = lambda *args: subprocess.check_output(['git', '-C', str(repo), *args]).decode('utf8').strip()
assert git('rev-parse', 'HEAD') == git('rev-parse', 'origin/feat/safari-ui') == revision
assert git('branch', '--show-current') == 'feat/safari-ui' and not git('status', '--porcelain', '--untracked-files=no')
token = sys.stdin.readline().strip()
assert token
slug = 'Ruobai-GIT/Rab'
api_root = 'https://api.github.com/repos/' + slug

class TagNotFound(RuntimeError):
    pass

def api(path='', method='GET', payload=None, asset=None):
    headers = {'Authorization': 'Bearer ' + token, 'User-Agent': 'Rab-verified-release', 'Accept': 'application/vnd.github+json'}
    content = None
    host = api_root
    if payload is not None:
        content = json.dumps(payload, ensure_ascii=False).encode('utf8')
        headers['Content-Type'] = 'application/json; charset=utf-8'
    if asset:
        assert asset in files and method == 'POST'
        host = 'https://uploads.github.com/repos/' + slug
        headers['Content-Type'] = 'application/vnd.android.package-archive' if asset.suffix == '.apk' else 'text/plain'
        content = asset.read_bytes()
    try:
        with request.urlopen(request.Request(host + path, data=content, headers=headers, method=method), timeout=180) as response:
            return json.load(response)
    except urllib.error.HTTPError as exc:
        if (method == 'GET' and path.startswith('/git/ref/tags/') and exc.code == 404
                and exc.geturl() == api_root + path and exc.headers and exc.headers.get('X-GitHub-Request-Id')):
            raise TagNotFound(f'GitHub tag lookup returned 404 for {path}') from None
        raise RuntimeError(f'GitHub {method} {path} returned {exc.code}') from None

def verify_tag_target(tag, revision):
    # GitHub honors an existing tag over the requested release target.
    try:
        ref = api('/git/ref/tags/' + tag)
    except TagNotFound:
        return
    target = ref.get('object') if isinstance(ref, dict) else None
    if (not isinstance(target, dict) or ref.get('ref') != 'refs/tags/' + tag
            or target.get('type') != 'commit' or target.get('sha') != revision):
        raise RuntimeError(f'Existing tag {tag} does not directly identify the verified commit')

for rid, workflow in ((run, 'm0.yml'), (rerun, 'emulator-rerun.yml')):
    live = api('/actions/runs/' + rid)
    assert live['head_sha'] == revision and live['head_branch'] == 'feat/safari-ui' and live['conclusion'] == 'success'
    assert live['event'] == 'workflow_dispatch' and live['path'].endswith('/' + workflow)
    evidence = read(base / rid / 'acceptance-rab.json')
    assert evidence['revision'] == revision and evidence['tests'] >= 376
    assert all(evidence['suites']['35']['localVault'].values()) and all(evidence['suites']['35']['systemAutofill'].values())
    assert all(evidence['suites']['35']['localVault'].get(key) is True
               for key in ('credentialOnly', 'cancelledCleanly', 'retry', 'reopened', 'updatedReopened'))
    if rid == rerun:
        upgrade = evidence['upgrade']
        assert upgrade['source_run'] == '52472956947' and int(upgrade['before_version_code']) == 20085
        assert upgrade['after_sha256'] == build['sha256'] and upgrade['before_uid'] == upgrade['after_uid'] and upgrade['cookie']
assert api('/branches/feat%2Fsafari-ui')['commit']['sha'] == revision
from rab_upgrade_evidence import verify as verify_upgrade
assert verify_upgrade(root) == read(root / 'acceptance-rab.json')['vaultUpgrade']
motion.verify_motion_evidence(run, rerun, revision)
release_dir = root / 'release'
release_dir.mkdir(exist_ok=True)
files = []
digest = lambda p: hashlib.sha256(p.read_bytes()).hexdigest()
for key, suffix, original in (('build', 'release', 'android-app-release.apk'),
                               ('arm64', 'arm64-release', 'android-app-arm64-release.apk')):
    record = package[key]
    assert record['signer'] == '4733acb721a44b28029cadd6dfafb26e8d98f8930136ab95eb0cecb28a498609'
    target = release_dir / f'Rab-{version}-{suffix}.apk'
    source = root / 'm0-apks' / original
    assert digest(source) == record['sha256']
    if not target.exists(): shutil.copyfile(source, target)
    assert digest(target) == record['sha256']
    checksum = target.with_name(target.name + '.sha256')
    checksum.write_text(record['sha256'] + '  ' + target.name + '\n', encoding='ascii', newline='\n')
    files.extend((target, checksum))
notes = (release_dir / 'release.md').read_text('utf8')
assert revision in notes and run in notes and rerun in notes and '0.2.85' in notes
assert all(digest(f) in notes and f.name in notes for f in files if f.suffix == '.apk')
assert not any(s in notes for s in ('C:/', 'D:/', 'Administrator', '@VERSION@'))
tag = 'v' + version
latest = api('/releases/latest')
assert latest['tag_name'] in ('v0.2.112', tag)
matches = [r for r in api('/releases?per_page=30') if r['tag_name'] == tag]
assert len(matches) <= 1
if command == 'draft':
    verify_tag_target(tag, revision)
if not matches:
    assert command == 'draft'
    release = api('/releases', 'POST', dict(tag_name=tag, target_commitish=revision, name='Rab ' + version,
                  body=notes, draft=True, prerelease=False))
else: release = matches[0]
route = '/releases/' + str(release['id'])

def verify(record, complete=True):
    assert record['tag_name'] == tag and record['target_commitish'] == revision and not record['prerelease']
    assert record['body'].replace('\r', '').strip() == notes.strip()
    assert len(record['assets']) == len({a['name'] for a in record['assets']})
    for asset in record['assets']:
        target = next(f for f in files if f.name == asset['name'])
        assert asset['state'] == 'uploaded' and asset['size'] == target.stat().st_size
        assert asset['digest'] == 'sha256:' + digest(target)
    if complete: assert len(record['assets']) == len(files)

def download_public(opener, url, target, expected_sha256, expected_size):
    for attempt in range(4):
        temporary = None
        try:
            with tempfile.NamedTemporaryFile(dir=target.parent, prefix=target.name + '.public-',
                                             suffix='.part', delete=False) as dst:
                temporary = Path(dst.name)
                checksum, size = hashlib.sha256(), 0
                with opener.open(request.Request(url, headers={'User-Agent': 'Rab-download-verification'}), timeout=90) as src:
                    while block := src.read(65536):
                        size += len(block)
                        if size > expected_size:
                            raise ValueError('download exceeds expected size')
                        checksum.update(block)
                        dst.write(block)
                if size != expected_size or checksum.hexdigest() != expected_sha256:
                    raise ValueError('download does not match the release asset')
            temporary.replace(target)
            return
        except (OSError, urllib.error.URLError, ValueError):
            if attempt == 3:
                # Redirect errors can contain a signed URL. Report only the public asset name.
                raise RuntimeError('Public download verification failed for ' + target.name) from None
            time.sleep(3)
        finally:
            if temporary is not None:
                temporary.unlink(missing_ok=True)

if command == 'draft':
    assert release['draft']
    verify(release, complete=False)
    for file in files:
        if any(a['name'] == file.name for a in release['assets']): continue
        asset = api(route + '/assets?name=' + urllib.parse.quote(file.name), 'POST', asset=file)
        assert asset['digest'] == 'sha256:' + digest(file)
    release = api(route)
    verify(release)
    print('Draft verified', tag, [(f.name, f.stat().st_size) for f in files])
elif command == 'publish':
    verify(release)
    assert release['draft'] and latest['tag_name'] == 'v0.2.112'
    verify_tag_target(tag, revision)
    release = api(route, 'PATCH', dict(draft=False, make_latest='true'))
    verify(release)
    assert not release['draft'] and api('/releases/latest')['id'] == release['id']
    assert api('/git/ref/tags/' + tag)['object']['sha'] == revision
    print('Published', release['html_url'])
elif command == 'download':
    verify(release)
    assert not release['draft']
    class PublicRedirect(request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, target):
            parsed = urllib.parse.urlsplit(target)
            assert parsed.scheme == 'https' and parsed.hostname in ('github.com', 'release-assets.githubusercontent.com',
                'objects.githubusercontent.com', 'github-releases.githubusercontent.com')
            return super().redirect_request(req, fp, code, msg, headers, target)
    public = request.build_opener(PublicRedirect)
    destination = Path('C:/Users/Administrator/Downloads')
    destination.mkdir(parents=True, exist_ok=True)
    for file in files:
        asset = next(a for a in release['assets'] if a['name'] == file.name)
        target = destination / file.name
        expected_sha256 = digest(file)
        download_public(public, asset['browser_download_url'], target, expected_sha256, asset['size'])
        assert target.stat().st_size == asset['size'] and digest(target) == expected_sha256
        print('Public download verified', target, expected_sha256)
elif command == 'about':
    assert not release['draft']
    description = 'Rab 是一款基于 Rust、Jetpack Compose 和 WebView 的 Android 浏览器，支持玻璃界面、双指标签手势、多线程下载、扫码、主题配色、锁屏验证的本机加密密码库和按网站授权的用户脚本。'
    result = api('', 'PATCH', dict(description=description))
    assert result['description'] == description
    print('Repository description updated')
