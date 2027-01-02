"""Strict shared candidate identity; pending configuration cannot execute."""
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import re
import sys

REPOSITORY = 'Ruobai-GIT/Rab'
REPOSITORY_ID = 1509667314
SUITES = frozenset({'m0-test-results-api29_x86_64_no_multi_profile',
                    'm0-test-results-api35_x86_64_full_suite',
                    'm0-test-results-api36_x86_64_ps16k'})
TOP_KEYS = frozenset({'schema', 'status', 'repository', 'repository_id', 'source_branch',
                      'revision', 'version', 'previous_release', 'tooling_branch',
                      'build', 'rerun', 'export', 'review'})


def require(value, message):
    if not value:
        raise ValueError(message)


def positive_int(value):
    return type(value) is int and value > 0


def fullmatch(pattern, value):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def validate(config, require_bound=True):
    require(isinstance(config, dict) and set(config) == TOP_KEYS, 'Candidate config schema fields differ')
    require(type(config['schema']) is int and config['schema'] == 1, 'Unsupported candidate config schema')
    require(config['repository'] == REPOSITORY and type(config['repository_id']) is int
            and config['repository_id'] == REPOSITORY_ID and config['source_branch'] == 'feat/safari-ui',
            'Candidate repository or source branch differs')
    require(config['status'] in ('pending', 'bound'), 'Unknown candidate binding status')
    require(fullmatch(r'ci/motion-evidence-[A-Za-z0-9._-]+', config['tooling_branch']), 'Use a distinct isolated evidence branch')
    if config['status'] == 'pending':
        require(not require_bound, 'Candidate source IDs are pending; network execution and publication are disabled')
        return deepcopy(config)
    require(fullmatch(r'[a-f0-9]{40}', config['revision']), 'Candidate requires a complete source revision')
    require(fullmatch(r'v0[.]2[.][0-9]+', config['previous_release']), 'Previous formal release tag is missing')
    seen_ids = set()
    for key, workflow in (('build', '.github/workflows/m0.yml'), ('rerun', '.github/workflows/emulator-rerun.yml')):
        run = config[key]
        fields = {'run_id', 'run_attempt', 'workflow', 'api35_job_id', 'artifacts'}
        if key == 'build':
            fields.add('run_number')
        require(isinstance(run, dict) and set(run) == fields, 'Unexpected run configuration fields: ' + key)
        require(positive_int(run['run_id']) and positive_int(run['run_attempt']) and positive_int(run['api35_job_id']),
                'Run, attempt and successful API35 job IDs must be positive integers')
        require(run['workflow'] == workflow, 'Source workflow path differs')
        expected_names = SUITES | ({'m0-apks', 'm0-vault-upgrade'} if key == 'build' else set())
        require(isinstance(run['artifacts'], list) and len(run['artifacts']) == len(expected_names), 'Incomplete source artifact table')
        names = set()
        for item in run['artifacts']:
            require(isinstance(item, dict) and set(item) == {'id', 'name', 'bytes', 'sha256'}, 'Unexpected source artifact fields')
            require(positive_int(item['id']) and item['id'] not in seen_ids, 'Repeated or invalid source artifact ID')
            seen_ids.add(item['id'])
            require(item['name'] in expected_names and item['name'] not in names, 'Repeated or unexpected source artifact name')
            names.add(item['name'])
            require(positive_int(item['bytes']) and fullmatch(r'[a-f0-9]{64}', item['sha256']), 'Source artifact size or SHA256 is invalid')
        require(names == expected_names, 'Required source artifact absent')
    require(config['build']['run_id'] != config['rerun']['run_id'], 'Build and rerun must be distinct')
    number = config['build']['run_number']
    require(positive_int(number) and config['version'] == '0.2.' + str(number), 'Candidate version differs from build run number')
    require(config['previous_release'] != 'v' + config['version'], 'Previous release cannot be the candidate itself')
    export = config['export']
    require(isinstance(export, dict) and set(export) == {'artifact_name', 'max_bytes', 'motion_frame_families'}, 'Unexpected export policy fields')
    require(export['artifact_name'] == f'rab-motion-{number}-audit', 'Compact output artifact name differs from candidate version')
    require(positive_int(export['max_bytes']) and export['max_bytes'] <= 80 * 1024**2, 'Compact export exceeds the reviewed 80 MiB budget')
    families = export['motion_frame_families']
    require(isinstance(families, list) and all(fullmatch(r'[0-9]{2,3}', name) for name in families)
            and len(families) == len(set(families)) and {'40', '65', '69', '70', '71'} <= set(families),
            'Required action-frame families cannot be omitted')
    review = config['review']
    require(isinstance(review, dict) and set(review) == {'expected_safari_ui_test_count', 'handoff_regression_test',
                                                       'visual_review_required', 'notes_hash_required_for_publish'}, 'Unexpected review policy fields')
    require(positive_int(review['expected_safari_ui_test_count']) and review['expected_safari_ui_test_count'] >= 33,
            'Safari test count contract is missing')
    require(fullmatch(r'[A-Za-z_][A-Za-z_0-9]*', review['handoff_regression_test']), 'Exact new handoff regression method must be bound')
    require(review['visual_review_required'] is True and review['notes_hash_required_for_publish'] is True,
            'Visual and reviewed-note publication checks cannot be disabled')
    return deepcopy(config)


def load(path, expected_sha256=None):
    raw = Path(path).read_bytes()
    actual_sha256 = hashlib.sha256(raw).hexdigest()
    if expected_sha256 is not None:
        require(fullmatch(r'[a-f0-9]{64}', expected_sha256) and actual_sha256 == expected_sha256,
                'Committed candidate configuration differs from reviewed SHA256')
    config = validate(json.loads(raw.decode('utf-8-sig')), require_bound=True)
    return config, actual_sha256


def self_test():
    checks = 0
    def bad(action):
        nonlocal checks
        try:
            action()
        except ValueError:
            checks += 1
            return
        raise AssertionError('Invalid or pending candidate accepted')
    config = {'schema': 1, 'status': 'bound', 'repository': REPOSITORY, 'repository_id': REPOSITORY_ID,
              'source_branch': 'feat/safari-ui', 'revision': 'a' * 40, 'version': '0.2.124',
              'previous_release': 'v0.2.112', 'tooling_branch': 'ci/motion-evidence-next',
              'build': {'run_id': 1, 'run_number': 124, 'run_attempt': 1, 'workflow': '.github/workflows/m0.yml', 'api35_job_id': 10, 'artifacts': []},
              'rerun': {'run_id': 2, 'run_attempt': 1, 'workflow': '.github/workflows/emulator-rerun.yml', 'api35_job_id': 20, 'artifacts': []},
              'export': {'artifact_name': 'rab-motion-124-audit', 'max_bytes': 80 * 1024**2, 'motion_frame_families': ['40', '65', '69', '70', '71']},
              'review': {'expected_safari_ui_test_count': 34, 'handoff_regression_test': 'newHandoffRegression',
                         'visual_review_required': True, 'notes_hash_required_for_publish': True}}
    next_id = 100
    for key in ('build', 'rerun'):
        for name in sorted(SUITES | ({'m0-apks', 'm0-vault-upgrade'} if key == 'build' else set())):
            config[key]['artifacts'].append({'id': next_id, 'name': name, 'bytes': 123, 'sha256': 'b' * 64})
            next_id += 1
    require(validate(config) == config, 'Valid candidate fixture rejected')
    checks += 1
    for path, value in ((('status',), 'pending'), (('revision',), '123'), (('version',), '0.2.123'),
                        (('tooling_branch',), 'main'), (('build', 'run_attempt'), True),
                        (('rerun', 'run_id'), 1), (('export', 'artifact_name'), 'rab-motion-123-audit'),
                        (('export', 'max_bytes'), 81 * 1024**2), (('export', 'motion_frame_families'), ['71']),
                        (('review', 'handoff_regression_test'), None), (('review', 'notes_hash_required_for_publish'), False),
                        (('review', 'visual_review_required'), False)):
        changed = deepcopy(config)
        target = changed
        for name in path[:-1]:
            target = target[name]
        target[path[-1]] = value
        bad(lambda changed=changed: validate(changed))
    changed = deepcopy(config)
    changed['rerun']['artifacts'][0]['id'] = changed['build']['artifacts'][0]['id']
    bad(lambda: validate(changed))
    changed = deepcopy(config)
    changed['build']['artifacts'][0]['sha256'] = '0' * 63
    bad(lambda: validate(changed))
    changed = deepcopy(config)
    changed['build']['artifacts'].pop()
    bad(lambda: validate(changed))
    print('PASS', checks, 'offline candidate-config binding and refusal checks; no files, network or credentials accessed.')


if __name__ == '__main__':
    require(sys.argv[1:] == ['--self-test'], 'Use --self-test; future runner/control/fetch import this module')
    self_test()
