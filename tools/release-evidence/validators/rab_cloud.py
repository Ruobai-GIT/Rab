"""Small authenticated GitHub client for the authorized Rab release workflow."""
from pathlib import Path
import json
import subprocess
import sys
import time
import urllib.error
import urllib.request

BASE = Path(__file__).resolve().parent
REPO = BASE.parents[2] / 'rust-android-browser'
API = 'https://api.github.com/repos/Ruobai-GIT/Rab'

def credential():
    raw = subprocess.check_output(['git', '-C', str(REPO), 'credential', 'fill'],
        input=b'protocol=https\nhost=github.com\npath=Ruobai-GIT/Rab.git\n\n',
        timeout=30).decode()
    values = dict(row.split('=', 1) for row in raw.splitlines() if '=' in row)
    token = values.get('password', '')
    if not token:
        raise RuntimeError('GitHub credential unavailable')
    return token

def api(path, method='GET', payload=None, token=None):
    token = token or credential()
    body = None if payload is None else json.dumps(payload, ensure_ascii=False).encode('utf8')
    req = urllib.request.Request(API + path, data=body, method=method, headers={
        'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
        'User-Agent': 'Rab-motion-workflow', 'Content-Type': 'application/json'})
    try:
        with urllib.request.urlopen(req, timeout=90) as response:
            return None if response.status == 204 else json.load(response)
    except urllib.error.HTTPError as error:
        raise RuntimeError(f'GitHub {method} {path} returned HTTP {error.code}') from None
    except (OSError, urllib.error.URLError) as error:
        raise RuntimeError(f'GitHub {method} {path} failed ({type(error).__name__})') from None

def status(run_id):
    token = credential()
    run = api('/actions/runs/' + run_id, token=token)
    jobs = api('/actions/runs/' + run_id + '/jobs?per_page=100', token=token)['jobs']
    print(json.dumps({'id': run['id'], 'revision': run['head_sha'], 'branch': run['head_branch'],
        'number': run['run_number'], 'status': run['status'], 'conclusion': run['conclusion'],
        'jobs': [{'name': j['name'], 'id': j['id'], 'status': j['status'],
                  'conclusion': j['conclusion'], 'active': next((s['name'] for s in j['steps']
                      if s['status'] == 'in_progress'), None),
                  'failed': [s['name'] for s in j['steps'] if s['conclusion'] == 'failure']} for j in jobs]},
        ensure_ascii=False, indent=2))

def dispatch_rerun(build_id, revision):
    token = credential()
    source = api('/actions/runs/' + build_id, token=token)
    assert source['head_sha'] == revision and source['head_branch'] == 'feat/safari-ui'
    assert source['conclusion'] == 'success' and source['path'] == '.github/workflows/m0.yml'
    assert api('/git/ref/heads/feat/safari-ui', token=token)['object']['sha'] == revision
    route = '/actions/workflows/emulator-rerun.yml'
    def matches():
        runs = api(route + '/runs?branch=feat%2Fsafari-ui&per_page=20', token=token)['workflow_runs']
        return [r for r in runs if r['head_sha'] == revision and r['event'] == 'workflow_dispatch']
    runs = matches()
    if not runs:
        api(route + '/dispatches', 'POST', {'ref': 'feat/safari-ui', 'inputs': {
            'source_run_id': build_id, 'upgrade_from_run_id': '52472956947', 'camera_only': False}}, token=token)
        for _ in range(18):
            time.sleep(5)
            runs = matches()
            if runs:
                break
    assert len(runs) == 1, 'Expected one exact-revision rerun'
    candidate = json.loads((BASE / 'latest-candidate.json').read_text('utf8'))
    assert candidate['revision'] == revision and str(candidate['build_run']) == build_id
    candidate['rerun'] = runs[0]['id']
    (BASE / 'latest-candidate.json').write_text(json.dumps(candidate, indent=2) + '\n', encoding='utf8')
    print(json.dumps({'id': runs[0]['id'], 'url': runs[0]['html_url'], 'status': runs[0]['status']}))

if __name__ == '__main__':
    command, *args = sys.argv[1:]
    if command == 'status':
        status(*args)
    elif command == 'rerun':
        dispatch_rerun(*args)
    elif command == 'authenticated':
        name, *arguments = args
        script = (BASE / name).resolve()
        assert script.parent == BASE and script.suffix == '.py'
        result = subprocess.run([sys.executable, str(script), *arguments],
            input=(credential() + '\n').encode('utf8'), check=False)
        raise SystemExit(result.returncode)
    else:
        raise SystemExit('Unknown command')
