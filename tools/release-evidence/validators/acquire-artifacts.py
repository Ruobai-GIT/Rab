"""Download bound Rab Actions artifacts with resumable, bounded Range requests.

Usage examples
  python -B acquire-artifacts.py RUN REVISION --filter 'm0-test-results-*'
  python -B acquire-artifacts.py RUN REVISION --early --total-seconds 3600
  python -B acquire-artifacts.py RUN REVISION --select-artifact ARTIFACT_ID
  python -B acquire-artifacts.py --self-test

This downloads artifacts and refreshes run/jobs/artifacts metadata. Existing
job-*.log files are preserved. It does not fetch job logs or run any build.
Credentials come from Git's credential helper, or stdin with --token-stdin.
The global time budget includes metadata, transfers, hashing and extraction.
Only *.pytransfer files belong to this downloader. Other partials are untouched.
If attempts uploaded the same artifact name, select the verified artifact ID.
all-artifacts.json preserves every record returned by GitHub.
"""
from contextlib import contextmanager
from pathlib import Path, PurePosixPath
import argparse
import fnmatch
import hashlib
import io
import json
import os
import re
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

BASE = Path(__file__).resolve().parent
REPO = BASE.parents[2] / 'rust-android-browser'
API = 'https://api.github.com/repos/Ruobai-GIT/Rab'
BRANCH = 'feat/safari-ui'
READ_TIMEOUT = 30.0
CHUNK_BYTES = 1024 * 1024
MAX_JSON = 16 * 1024 * 1024
MAX_ZIP_ENTRIES = 20000
MAX_ENTRY_BYTES = 512 * 1024 * 1024
MAX_UNPACKED_BYTES = 2 * 1024 * 1024 * 1024
RESERVED_WINDOWS = {'CON', 'PRN', 'AUX', 'NUL'} | {f'{p}{i}' for p in ('COM', 'LPT') for i in range(1, 10)}


class AcquireError(RuntimeError):
    pass


def require(condition, message):
    if not condition:
        raise AcquireError(message)


class Deadline:
    def __init__(self, seconds, clock=time.monotonic, sleeper=time.sleep):
        self.clock = clock
        self.sleeper = sleeper
        self.end = clock() + seconds

    def remaining(self):
        value = self.end - self.clock()
        require(value > 0, 'Global acquisition time limit reached')
        return value

    def timeout(self):
        return min(READ_TIMEOUT, self.remaining())

    def pause(self, seconds):
        self.sleeper(min(seconds, self.remaining()))
        self.remaining()


def checked_url(url, api=False):
    try:
        parts = urllib.parse.urlsplit(url)
        port = parts.port
    except ValueError:
        raise AcquireError('Malformed download URL') from None
    require(parts.scheme == 'https' and port in (None, 443) and not parts.username
            and not parts.password and not parts.fragment, 'Unsafe download URL')
    if api:
        require(parts.hostname == 'api.github.com' and parts.path.startswith('/repos/Ruobai-GIT/Rab/'),
                'Unexpected GitHub API URL')
    else:
        require(bool(re.fullmatch(r'productionresultssa[0-9]+[.]blob[.]core[.]windows[.]net', parts.hostname or '')),
                'Unexpected artifact blob host')
    return url


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def response_timeout(response, seconds):
    # urllib's HTTPResponse wraps a socket in fp.raw. Reset before every read so
    # a slow stream cannot extend an individual read or the global time budget.
    try:
        if response.fp is None and response.isclosed():
            return  # The final data read can close the socket before the EOF read.
        response.fp.raw._sock.settimeout(seconds)
    except AttributeError:
        raise AcquireError('Cannot enforce the response read deadline') from None


def read_bounded(response, maximum, deadline):
    output = io.BytesIO()
    while True:
        response_timeout(response, deadline.timeout())
        block = response.read1(min(65536, maximum - output.tell() + 1))
        deadline.remaining()
        if not block:
            return output.getvalue()
        require(output.tell() + len(block) <= maximum, 'Response exceeds its allowed byte count')
        output.write(block)


def header(response, name):
    values = response.headers.get_all(name) if hasattr(response.headers, 'get_all') else None
    if values is not None:
        require(len(values) == 1, 'Duplicate response header ' + name)
        return values[0]
    return response.headers.get(name)


class Transport:
    def __init__(self, token, deadline, opener=None):
        require(bool(token) and not any(c in token for c in '\r\n'), 'GitHub credential unavailable')
        self.token = token
        self.deadline = deadline
        self.opener = opener or urllib.request.build_opener(NoRedirect())

    def open(self, url, api=False, extra=None):
        checked_url(url, api=api)
        headers = {'User-Agent': 'Rab-bounded-artifact-acquisition', 'Accept-Encoding': 'identity'}
        if api:
            headers.update({'Authorization': 'Bearer ' + self.token, 'Accept': 'application/vnd.github+json'})
        if extra:
            require(not any(k.lower() == 'authorization' for k in extra), 'Unexpected credential header')
            headers.update(extra)
        return self.opener.open(urllib.request.Request(url, headers=headers, method='GET'),
                                timeout=self.deadline.timeout())

    def api(self, path):
        require(path.startswith('/') and not any(c in path for c in '\r\n#'), 'Invalid API route')
        for attempt in range(5):
            try:
                with self.open(API + path, api=True) as response:
                    require(response.status == 200, 'Unexpected GitHub API response')
                    return json.loads(read_bounded(response, MAX_JSON, self.deadline))
            except urllib.error.HTTPError as error:
                code = error.code
                error.close()
                if code not in (429, 500, 502, 503, 504) or attempt == 4:
                    raise AcquireError('GitHub metadata returned HTTP ' + str(code)) from None
            except (OSError, urllib.error.URLError, ValueError) as error:
                if attempt == 4:
                    raise AcquireError('GitHub metadata transfer failed (' + type(error).__name__ + ')') from None
            self.deadline.pause(min(2 ** attempt, 8))
        raise AcquireError('GitHub metadata retries exhausted')

    def signed_url(self, artifact_id):
        require(type(artifact_id) is int and artifact_id > 0, 'Invalid artifact ID')
        route = '/actions/artifacts/' + str(artifact_id) + '/zip'
        for attempt in range(5):
            try:
                response = self.open(API + route, api=True)
            except urllib.error.HTTPError as error:
                try:
                    if error.code == 302:
                        locations = error.headers.get_all('Location')
                        require(locations is not None and len(locations) == 1, 'Missing or duplicate artifact redirect')
                        return checked_url(locations[0])
                    code = error.code
                finally:
                    error.close()
                if code not in (429, 500, 502, 503, 504) or attempt == 4:
                    raise AcquireError('GitHub artifact redirect returned HTTP ' + str(code)) from None
            except (OSError, urllib.error.URLError) as error:
                if attempt == 4:
                    raise AcquireError('GitHub artifact redirect failed (' + type(error).__name__ + ')') from None
            else:
                response.close()
                raise AcquireError('GitHub artifact endpoint did not return a 302 redirect')
            self.deadline.pause(min(2 ** attempt, 8))
        raise AcquireError('GitHub redirect retries exhausted')

    def range(self, url, start, end, total):
        with self.open(url, extra={'Range': f'bytes={start}-{end}'}) as response:
            require(response.status == 206, 'Blob did not honor the Range request')
            match = re.fullmatch(r'bytes ([0-9]+)-([0-9]+)/([0-9]+)', header(response, 'Content-Range') or '')
            require(match is not None and tuple(map(int, match.groups())) == (start, end, total),
                    'Blob Content-Range differs from the requested artifact slice')
            require(header(response, 'Content-Length') == str(end - start + 1), 'Blob Content-Length differs')
            require(header(response, 'Content-Encoding') in (None, '', 'identity'), 'Unexpected blob content encoding')
            raw = read_bounded(response, end - start + 1, self.deadline)
            require(len(raw) == end - start + 1, 'Incomplete artifact slice')
            return raw


def paginated(transport, route, key):
    items, expected = [], None
    for page in range(1, 101):
        result = transport.api(route + f'?per_page=100&page={page}')
        require(type(result.get('total_count')) is int and 0 <= result['total_count'] <= 10000, 'Invalid page count')
        if expected is None:
            expected = result['total_count']
        require(result['total_count'] == expected and isinstance(result.get(key), list), 'Metadata changed while paging')
        batch = result[key]
        require(len(batch) <= 100, 'Oversized metadata page')
        items.extend(batch)
        if len(batch) < 100:
            require(len(items) == expected, 'Incomplete paginated metadata')
            return items
    raise AcquireError('Metadata pagination limit reached')


def validate_metadata(run, jobs, artifacts, run_id, revision, early=False):
    require(type(run.get('id')) is int and run['id'] == int(run_id), 'Wrong workflow run ID')
    require(run.get('head_sha') == revision and run.get('head_branch') == BRANCH, 'Wrong workflow branch or revision')
    require(early or (run.get('status') == 'completed' and run.get('conclusion') == 'success'),
            'Workflow must succeed before normal acquisition, use --early for diagnostics')
    for job in jobs:
        require(type(job.get('id')) is int and job['id'] > 0 and job.get('run_id') == run['id']
                and job.get('head_sha') == revision and job.get('head_branch') == BRANCH, 'Job ownership differs')
    require(len(jobs) == len({job['id'] for job in jobs}), 'Duplicate workflow job IDs')
    ids = set()
    for item in artifacts:
        name = item.get('name', '')
        require(bool(re.fullmatch(r'm0-[A-Za-z0-9_-]+', name)), 'Unexpected artifact name')
        require(type(item.get('id')) is int and item['id'] > 0 and item['id'] not in ids,
                'Duplicate or invalid artifact identity')
        ids.add(item['id'])
        bound = item.get('workflow_run', {})
        require(type(bound.get('id')) is int and bound['id'] == run['id'] and bound.get('head_sha') == revision
                and bound.get('head_branch') == BRANCH, 'Artifact workflow ownership differs')
        require(item.get('expired') is False, 'Artifact is expired')
        require(type(item.get('size_in_bytes')) is int and 0 < item['size_in_bytes'] <= 4 * 1024 ** 3,
                'Invalid artifact byte count')
        require(bool(re.fullmatch(r'sha256:[a-f0-9]{64}', item.get('digest', ''))), 'Invalid artifact SHA-256')


def resolve_artifacts(artifacts, artifact_ids, pattern):
    require(len(artifact_ids) == len(set(artifact_ids)), 'Repeated explicit artifact ID')
    require(set(artifact_ids) <= {item['id'] for item in artifacts},
            'Explicit artifact ID is absent from this run')
    by_name = {}
    for item in artifacts:
        by_name.setdefault(item['name'], []).append(item)
    resolved = []
    for name, records in by_name.items():
        if len(records) == 1:
            resolved.extend(records)
            continue
        explicit = [item for item in records if item['id'] in artifact_ids]
        require(len(explicit) <= 1, 'Select only one artifact ID for ' + name)
        if explicit:
            resolved.extend(explicit)
        else:
            require(not fnmatch.fnmatchcase(name, pattern),
                    f'Multiple artifacts named {name}. Use --select-artifact with the verified ID')
    return resolved


def write_json(path, value):
    # A unique temporary avoids sharing acquire.ps1's .part or .transfer paths.
    handle, name = tempfile.mkstemp(prefix=path.name + '.pymeta-', suffix='.tmp', dir=path.parent)
    temporary = Path(name)
    try:
        with os.fdopen(handle, 'w', encoding='utf8', newline='\n') as stream:
            json.dump(value, stream, indent=2, ensure_ascii=False)
            stream.write('\n')
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def file_sha(path, deadline):
    result = hashlib.sha256()
    with path.open('rb') as stream:
        while block := stream.read(CHUNK_BYTES):
            deadline.remaining()
            result.update(block)
    deadline.remaining()
    return result.hexdigest()


def transfer_ranges(stream, start, total, fetch, deadline, chunk_bytes=CHUNK_BYTES):
    require(0 <= start <= total and chunk_bytes > 0, 'Invalid resume offset')
    while start < total:
        deadline.remaining()
        end = min(start + chunk_bytes, total) - 1
        raw = fetch(start, end, total)
        require(len(raw) == end - start + 1, 'Incomplete range was not committed')
        stream.write(raw)
        stream.flush()
        start = end + 1
    return start


def download_artifact(root, item, run, transport):
    archive = root / (item['name'] + '.zip')
    total = item['size_in_bytes']
    expected = item['digest'].removeprefix('sha256:')
    if archive.exists():
        require(archive.is_file() and not archive.is_symlink() and archive.stat().st_size == total
                and file_sha(archive, transport.deadline) == expected, 'Existing artifact ZIP differs, preserved')
        return archive
    partial = root / (item['name'] + '.pytransfer')
    sidecar = root / (item['name'] + '.pytransfer.json')
    binding = {'run': run['id'], 'revision': run['head_sha'], 'branch': BRANCH, 'artifact': item['id'],
               'name': item['name'], 'size': total, 'digest': item['digest']}
    require(not partial.is_symlink() and not sidecar.is_symlink(), 'Unexpected partial symlink')
    if partial.exists():
        require(sidecar.is_file() and json.loads(sidecar.read_text('utf-8-sig')) == binding,
                'Partial belongs to different artifact metadata, preserved')
        require(partial.is_file() and partial.stat().st_size <= total, 'Partial size is invalid, preserved')
    else:
        if sidecar.exists():
            require(json.loads(sidecar.read_text('utf-8-sig')) == binding, 'Partial sidecar differs, preserved')
        write_json(sidecar, binding)
    signed = None
    def fetch(start, end, size):
        nonlocal signed
        for attempt in range(8):
            try:
                if signed is None:
                    signed = transport.signed_url(item['id'])
                return transport.range(signed, start, end, size)
            except urllib.error.HTTPError as error:
                code = error.code
                error.close()
                if code in (401, 403):
                    signed = None
                elif code not in (408, 429, 500, 502, 503, 504):
                    raise AcquireError('Artifact slice returned HTTP ' + str(code)) from None
                reason = 'HTTP ' + str(code)
            except (OSError, urllib.error.URLError) as error:
                reason = type(error).__name__
            if attempt == 7:
                raise AcquireError('Artifact slice retries exhausted (' + reason + ')') from None
            print(f'Retrying {item["name"]} at {start}/{size} ({reason})', flush=True)
            transport.deadline.pause(min(2 ** attempt, 8))
        raise AcquireError('Artifact retries exhausted')
    start = partial.stat().st_size if partial.exists() else 0
    print(f'Downloading {item["name"]} at {start}/{total} with {CHUNK_BYTES}-byte ranges', flush=True)
    with partial.open('ab') as stream:
        transfer_ranges(stream, start, total, fetch, transport.deadline)
    require(partial.stat().st_size == total and file_sha(partial, transport.deadline) == expected,
            'Artifact checksum differs, partial preserved for inspection')
    require(not archive.exists(), 'Artifact ZIP appeared concurrently, partial preserved')
    partial.rename(archive)
    sidecar.unlink()
    return archive


def safe_members(source):
    members = source.infolist()
    require(0 < len(members) <= MAX_ZIP_ENTRIES, 'Invalid ZIP entry count')
    seen, files, total = set(), set(), 0
    result = []
    for item in members:
        name = item.orig_filename
        require(name == item.filename, 'ZIP library normalized the original entry name')
        require(name and '\\' not in name and not any(ord(c) < 32 for c in name), 'Unsafe ZIP entry name')
        stripped = name[:-1] if name.endswith('/') else name
        parts = stripped.split('/')
        require(all(p and p not in ('.', '..') and ':' not in p and p == p.rstrip(' .')
                    and p.split('.')[0].upper() not in RESERVED_WINDOWS for p in parts), 'Unsafe ZIP path component')
        require(not PurePosixPath(stripped).is_absolute(), 'Absolute ZIP path')
        key = '/'.join(parts).casefold()
        require(key not in seen, 'Duplicate ZIP path, including Windows case aliases')
        seen.add(key)
        mode = (item.external_attr >> 16) & 0xffff
        kind = stat.S_IFMT(mode)
        require(kind in (0, stat.S_IFREG, stat.S_IFDIR) and not item.flag_bits & 1, 'Special or encrypted ZIP entry')
        require(0 <= item.file_size <= MAX_ENTRY_BYTES, 'ZIP entry exceeds extraction limit')
        require(not item.is_dir() or item.file_size == 0, 'Nonempty ZIP directory')
        total += item.file_size
        require(total <= MAX_UNPACKED_BYTES, 'ZIP exceeds extraction size limit')
        if not item.is_dir():
            files.add(key)
        result.append((item, parts))
    for _, parts in result:
        require(not any('/'.join(parts[:i]).casefold() in files for i in range(1, len(parts))),
                'ZIP file is used as a parent directory')
    return result


def safe_destination(folder, parts):
    target = folder.joinpath(*parts)
    require(folder.resolve() in target.resolve().parents, 'ZIP destination escapes extraction folder')
    current = folder
    for part in parts:
        current /= part
        require(not current.is_symlink() and not (hasattr(current, 'is_junction') and current.is_junction()),
                'Existing extraction contains a link or junction')
    return target


def extract_archive(archive, folder, deadline):
    with zipfile.ZipFile(archive) as source:
        members = safe_members(source)
        if folder.exists():
            require(folder.is_dir() and not folder.is_symlink()
                    and not (hasattr(folder, 'is_junction') and folder.is_junction()), 'Unsafe existing artifact folder')
            for item, parts in members:
                deadline.remaining()
                target = safe_destination(folder, parts)
                if item.is_dir():
                    require(target.is_dir(), 'Existing artifact directory differs')
                    continue
                require(target.is_file() and target.stat().st_size == item.file_size, 'Existing extracted file differs, preserved')
                expected = hashlib.sha256()
                with source.open(item) as stream:
                    while block := stream.read(CHUNK_BYTES):
                        deadline.remaining()
                        expected.update(block)
                require(file_sha(target, deadline) == expected.hexdigest(), 'Existing extracted file digest differs, preserved')
            return
        temporary = Path(tempfile.mkdtemp(prefix=folder.name + '.pyextract-', dir=folder.parent))
        try:
            require(temporary.resolve().parent == folder.parent.resolve(), 'Unexpected extraction staging path')
            for item, parts in members:
                deadline.remaining()
                target = safe_destination(temporary, parts)
                if item.is_dir():
                    target.mkdir(parents=True, exist_ok=True)
                    continue
                target.parent.mkdir(parents=True, exist_ok=True)
                with source.open(item) as src, target.open('xb') as dst:
                    copied = 0
                    while block := src.read(CHUNK_BYTES):
                        deadline.remaining()
                        copied += len(block)
                        require(copied <= item.file_size, 'ZIP entry exceeded declared size')
                        dst.write(block)
                    require(copied == item.file_size, 'ZIP entry is truncated')
            require(not folder.exists(), 'Artifact folder appeared concurrently')
            temporary.rename(folder)
        finally:
            # Only remove this invocation's verified, uniquely named staging path.
            if temporary.exists():
                require(temporary.resolve().parent == folder.parent.resolve()
                        and temporary.name.startswith(folder.name + '.pyextract-'), 'Refusing unsafe staging cleanup')
                shutil.rmtree(temporary)


def credential(from_stdin=False):
    if from_stdin:
        token = sys.stdin.readline().strip()
    else:
        environment = dict(os.environ, GIT_TERMINAL_PROMPT='0', GCM_INTERACTIVE='Never')
        try:
            raw = subprocess.check_output(['git', '-C', str(REPO), 'credential', 'fill'],
                input=b'protocol=https\nhost=github.com\npath=Ruobai-GIT/Rab.git\n\n',
                timeout=30, env=environment, stderr=subprocess.DEVNULL).decode('utf8')
        except (OSError, subprocess.SubprocessError, UnicodeError):
            raise AcquireError('GitHub credential helper failed') from None
        token = dict(row.split('=', 1) for row in raw.splitlines() if '=' in row).get('password', '')
    require(bool(token) and not any(c in token for c in '\r\n'), 'GitHub credential unavailable')
    return token


def self_test():
    """Exercise security decisions and partial-response handling entirely in memory."""
    import copy
    import email.message
    import types
    checks = 0
    def good(call):
        nonlocal checks
        value = call()
        checks += 1
        return value
    def bad(call):
        nonlocal checks
        try:
            call()
        except (AcquireError, ValueError, KeyError):
            checks += 1
            return
        raise AssertionError('Negative fixture accepted')
    blob = 'https://productionresultssa7.blob.core.windows.net/actions/file?sig=private'
    good(lambda: checked_url(blob))
    good(lambda: checked_url(API + '/actions/runs/1', api=True))
    for url in ('http://productionresultssa7.blob.core.windows.net/a', 'https://evil.blob.core.windows.net/a',
                'https://productionresultssa7.blob.core.windows.net.evil.test/a', 'https://user@productionresultssa7.blob.core.windows.net/a',
                'https://productionresultssa7.blob.core.windows.net:444/a', 'https://productionresultssa7.blob.core.windows.net/a#fragment'):
        bad(lambda url=url: checked_url(url))
    for url in (blob, 'https://api.github.com.evil.test/repos/Ruobai-GIT/Rab/x', 'https://api.github.com/repos/another/repo/x'):
        bad(lambda url=url: checked_url(url, api=True))
    now = [0.]
    deadline = Deadline(10, clock=lambda: now[0], sleeper=lambda seconds: now.__setitem__(0, now[0] + seconds))
    good(lambda: require(deadline.timeout() == 10, 'wrong deadline'))
    now[0] = 10
    bad(deadline.remaining)
    now[0] = 0
    class FakeResponse:
        def __init__(self, data=b'abc', status=206, headers=None):
            self.data = io.BytesIO(data)
            self.status = status
            self.headers = email.message.Message()
            for key, value in (headers or {'Content-Range':'bytes 0-2/3','Content-Length':'3'}).items():
                self.headers[key] = value
            self.timeouts = []
            self.fp = types.SimpleNamespace(raw=types.SimpleNamespace(_sock=types.SimpleNamespace(settimeout=self.timeouts.append)))
        def read1(self, n): return self.data.read(min(n, 2))
        def close(self): pass
        def __enter__(self): return self
        def __exit__(self, *args): self.close()
    class FakeOpener:
        def __init__(self): self.calls=[]; self.response=FakeResponse()
        def open(self, req, timeout):
            self.calls.append((req.full_url,dict(req.header_items()),timeout))
            return self.response
    opener = FakeOpener()
    transport = Transport('private-token', deadline, opener)
    good(lambda: transport.range(blob, 0, 2, 3))
    good(lambda: require(not any(k.lower()=='authorization' for k in opener.calls[-1][1]), 'blob leaked authorization'))
    transport.open(API + '/actions/runs/1', api=True).close()
    good(lambda: require(opener.calls[-1][1]['Authorization']=='Bearer private-token', 'API missing scoped token'))
    good(lambda: require(all(0 < timeout <= READ_TIMEOUT for timeout in opener.response.timeouts), 'wrong read timeout'))
    class CloseAtEnd(FakeResponse):
        def read1(self, n):
            block = super().read1(n)
            if self.data.tell() == len(self.data.getvalue()):
                self.fp = None
            return block
        def isclosed(self): return self.fp is None
    opener.response = CloseAtEnd()
    good(lambda: require(transport.range(blob, 0, 2, 3) == b'abc', 'Closed at EOF'))
    opener.response = CloseAtEnd(b'ab')
    bad(lambda: transport.range(blob, 0, 2, 3))
    bad(lambda: transport.open(blob, extra={'Authorization':'leak'}))
    for status, hdrs, data in ((200,{},b'abc'), (206,{'Content-Range':'bytes 1-3/3','Content-Length':'3'},b'abc'),
            (206,{'Content-Range':'bytes 0-2/4','Content-Length':'3'},b'abc'),
            (206,{'Content-Range':'bytes 0-2/3','Content-Length':'4'},b'abcd'),
            (206,{'Content-Range':'bytes 0-2/3','Content-Length':'3','Content-Encoding':'gzip'},b'abc'),
            (206,{'Content-Range':'bytes 0-2/3','Content-Length':'3'},b'ab'),
            (206,{'Content-Range':'bytes 0-2/3','Content-Length':'3'},b'abcd')):
        opener.response=FakeResponse(data,status,hdrs)
        bad(lambda: transport.range(blob,0,2,3))
    response=FakeResponse(); response.headers['Content-Range']='bytes 0-2/3'
    bad(lambda: header(response,'Content-Range'))
    payload=b'0123456789abcdef'
    for start in range(len(payload)+1):
        stream=io.BytesIO(payload[:start]); stream.seek(0,2)
        good(lambda start=start,stream=stream: transfer_ranges(stream,start,len(payload),lambda a,b,t:payload[a:b+1],deadline,3))
        good(lambda stream=stream: require(stream.getvalue()==payload,'resume bytes differ'))
    stream=io.BytesIO(b'012'); stream.seek(0,2)
    bad(lambda: transfer_ranges(stream,3,len(payload),lambda a,b,t:b'',deadline,3))
    good(lambda: require(stream.getvalue()==b'012','partial slice committed'))
    run={'id':1,'head_sha':'a'*40,'head_branch':BRANCH,'status':'completed','conclusion':'success'}
    job={'id':2,'run_id':1,'head_sha':'a'*40,'head_branch':BRANCH}
    item={'id':3,'name':'m0-test','workflow_run':{'id':1,'head_sha':'a'*40,'head_branch':BRANCH},
          'expired':False,'size_in_bytes':12,'digest':'sha256:'+'b'*64}
    good(lambda: validate_metadata(run,[job],[item],'1','a'*40))
    for key,value in (('id',2),('id',True),('head_sha','b'*40),('head_branch','main'),('status','in_progress'),('conclusion','failure')):
        altered=copy.deepcopy(run); altered[key]=value
        bad(lambda altered=altered:validate_metadata(altered,[job],[item],'1','a'*40))
    altered=copy.deepcopy(run); altered['status']='in_progress'; altered['conclusion']=None
    good(lambda:validate_metadata(altered,[job],[item],'1','a'*40,True))
    for key,value in (('id',2),('head_sha','b'*40),('head_branch','main')):
        altered=copy.deepcopy(item);altered['workflow_run'][key]=value
        bad(lambda altered=altered:validate_metadata(run,[job],[altered],'1','a'*40))
    for key,value in (('name','../m0-test'),('expired',True),('digest','sha256:'+'0'*63),('size_in_bytes',0)):
        altered=copy.deepcopy(item);altered[key]=value
        bad(lambda altered=altered:validate_metadata(run,[job],[altered],'1','a'*40))
    bad(lambda:validate_metadata(run,[job,job],[item],'1','a'*40))
    bad(lambda:validate_metadata(run,[job],[item,item],'1','a'*40))
    other_attempt = dict(item, id=4)
    unique = dict(item, id=5, name='m0-apks')
    records = [item, other_attempt, unique]
    good(lambda: validate_metadata(run, [job], records, '1', 'a'*40))
    good(lambda: require(resolve_artifacts(records, [], 'm0-apks') == [unique], 'Ambiguous artifact was selected'))
    good(lambda: require(resolve_artifacts(records, [4], '*') == [other_attempt, unique], 'Explicit artifact was not selected'))
    for ids in ([], [3, 4], [4, 4], [9]):
        bad(lambda ids=ids: resolve_artifacts(records, ids, '*'))
    def test_zip(names):
        entries=[]
        for name in names:
            z=zipfile.ZipInfo(name);z.file_size=0;entries.append(z)
        return types.SimpleNamespace(infolist=lambda:entries)
    good(lambda:safe_members(test_zip(['device-info/','device-info/frame.png','summary.json'])))
    for names in (['../x'],['/x'],['C:/x'],['a\\b'],['a//b'],['a/./b'],['a./b'],['a /b'],['con.txt'],
                  ['a','A'],['a/','a'],['a','a/b'],['a:b'],['a\x00b']):
        bad(lambda names=names:safe_members(test_zip(names)))
    symlink=zipfile.ZipInfo('link');symlink.external_attr=(stat.S_IFLNK|0o777)<<16
    bad(lambda:safe_members(types.SimpleNamespace(infolist=lambda:[symlink])))
    oversized=zipfile.ZipInfo('big');oversized.file_size=MAX_ENTRY_BYTES+1
    bad(lambda:safe_members(types.SimpleNamespace(infolist=lambda:[oversized])))
    encrypted=zipfile.ZipInfo('secret');encrypted.flag_bits=1
    bad(lambda:safe_members(types.SimpleNamespace(infolist=lambda:[encrypted])))
    print(f'PASS {checks} in-memory checks. No network, credential helper, files or caches accessed.')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('run', nargs='?')
    parser.add_argument('revision', nargs='?')
    parser.add_argument('--early', action='store_true')
    parser.add_argument('--filter', default='*')
    parser.add_argument('--select-artifact', type=int, action='append', default=[], metavar='ARTIFACT_ID',
                        help='select a verified artifact ID when multiple attempts uploaded the same name')
    parser.add_argument('--total-seconds', type=int, default=3600)
    parser.add_argument('--token-stdin', action='store_true')
    parser.add_argument('--self-test', action='store_true')
    args = parser.parse_args()
    if args.self_test:
        require(args.run is None and args.revision is None, '--self-test takes no run or revision')
        self_test()
        return
    require(bool(re.fullmatch(r'[0-9]+', args.run or '')) and bool(re.fullmatch(r'[a-f0-9]{40}', args.revision or '')),
            'Supply numeric RUN and a 40-character lowercase revision')
    require(30 <= args.total_seconds <= 14400, 'Total time must be 30 to 14400 seconds')
    deadline = Deadline(args.total_seconds)
    transport = Transport(credential(args.token_stdin), deadline)
    run = transport.api('/actions/runs/' + args.run)
    jobs = paginated(transport, '/actions/runs/' + args.run + '/jobs', 'jobs')
    artifacts = paginated(transport, '/actions/runs/' + args.run + '/artifacts', 'artifacts')
    validate_metadata(run, jobs, artifacts, args.run, args.revision, args.early)
    resolved = resolve_artifacts(artifacts, args.select_artifact, args.filter)
    selected = sorted((item for item in resolved if fnmatch.fnmatchcase(item['name'], args.filter)),
                      key=lambda item: item['size_in_bytes'])
    require(selected, 'No artifact matches the requested filter')
    root = BASE / args.run
    root.mkdir(exist_ok=True)
    require(root.resolve().parent == BASE.resolve() and not root.is_symlink()
            and not (hasattr(root, 'is_junction') and root.is_junction()), 'Unsafe run cache directory')
    cached_run = root / 'run.json'
    if cached_run.exists():
        old = json.loads(cached_run.read_text('utf-8-sig'))
        require(old.get('id') == run['id'] and old.get('head_sha') == args.revision
                and old.get('head_branch') == BRANCH, 'Existing run cache identity differs')
    for name, value in (('run',run),('jobs',jobs),('artifacts',resolved),('all-artifacts',artifacts)):
        deadline.remaining()
        write_json(root / (name + '.json'), value)
    print(f'Bound run {run["id"]} revision {args.revision}, {len(selected)} selected artifacts, '
          f'global budget {args.total_seconds}s, read timeout {int(READ_TIMEOUT)}s', flush=True)
    for item in selected:
        archive = download_artifact(root, item, run, transport)
        extract_archive(archive, root / item['name'], deadline)
        print(f'Verified {item["name"]} {item["size_in_bytes"]}', flush=True)


if __name__ == '__main__':
    try:
        main()
    except (AcquireError, OSError, ValueError, KeyError, zipfile.BadZipFile, urllib.error.URLError) as error:
        # urllib exceptions may embed a signed URL. Report safe messages only.
        message = str(error) if isinstance(error, AcquireError) else type(error).__name__
        print('Acquisition failed - ' + message, file=sys.stderr)
        raise SystemExit(1)
