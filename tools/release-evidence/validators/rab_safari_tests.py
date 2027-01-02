"""Bind SafariUiTest execution to the exact checked Git source revision."""
from pathlib import Path
from collections import Counter
import hashlib
import re
import subprocess

REPO = Path(r'D:/AI/GONGZUOQU/CODEX/rust-android-browser')
SOURCE = 'android-app/src/androidTest/java/dev/m0browser/test/SafariUiTest.kt'
TEST_CLASS = 'dev.m0browser.test.SafariUiTest'
PIXEL_TEST = 'selectedStartPageKeepsRealRowsAndScrollThroughTheCardHandoff'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def mask_noncode(source):
    """Mask Kotlin comments/strings while retaining line and token positions."""
    result, i, n = list(source), 0, len(source)
    while i < n:
        start, end = i, None
        if source.startswith('//', i):
            end = source.find('\n', i + 2)
            if end < 0: end = n
        elif source.startswith('/*', i):
            depth, j = 1, i + 2
            while j < n and depth:
                if source.startswith('/*', j): depth += 1; j += 2
                elif source.startswith('*/', j): depth -= 1; j += 2
                else: j += 1
            require(depth == 0, 'Unterminated Kotlin comment')
            end = j
        elif source.startswith('"""', i):
            j = source.find('"""', i + 3)
            require(j >= 0, 'Unterminated Kotlin raw string')
            end = j + 3
        elif source[i] in ('"', "'"):
            delimiter, j = source[i], i + 1
            while j < n:
                if source[j] == '\\': j += 2
                elif source[j] == delimiter: break
                else: j += 1
            require(j < n, 'Unterminated Kotlin string or character')
            end = j + 1
        if end is None:
            i += 1
        else:
            for j in range(start, end):
                if source[j] != '\n': result[j] = ' '
            i = end
    return ''.join(result)


def names_from_source(source):
    code = mask_noncode(source)
    require(re.search(r'\bclass\s+SafariUiTest\b', code) is not None, 'Expected SafariUiTest class is missing')
    annotations = re.findall(r'(?<![A-Za-z_0-9])@Test\b', code)
    names = re.findall(r'^[ \t]*@Test[ \t]*\n[ \t]*fun[ \t]+([A-Za-z_][A-Za-z_0-9]*)[ \t]*\(', code, re.M)
    require(names and len(names) == len(annotations) and len(set(names)) == len(names),
            'Unsupported, missing, or duplicated @Test method declarations')
    return names


def source_contract(revision):
    require(re.fullmatch(r'[0-9a-f]{40}', revision) is not None, 'Expected complete Git revision')
    def git(*args):
        result = subprocess.run(['git', '-C', str(REPO), *args], capture_output=True, timeout=20)
        require(result.returncode == 0, 'Cannot read bound SafariUiTest Git source')
        return result.stdout
    raw = git('show', revision + ':' + SOURCE)
    blob = git('rev-parse', revision + ':' + SOURCE).decode('ascii').strip()
    actual = hashlib.sha1(b'blob ' + str(len(raw)).encode('ascii') + b'\0' + raw).hexdigest()
    require(actual == blob, 'SafariUiTest source does not match its Git blob')
    names = names_from_source(raw.decode('utf8'))
    return dict(revision=revision, path=SOURCE, gitBlob=blob, expectedCount=len(names), methods=names)


def verify_execution(summary, runner, contract):
    names, expected = contract['methods'], contract['expectedCount']
    require(len(names) == expected and len(set(names)) == expected and expected > 0, 'Invalid source test contract')
    counts = re.findall(r'^OK \((\d+) tests?\)[ \t]*$', summary, re.M)
    require(len(counts) == 1 and int(counts[0]) == expected, 'SafariUiTest count differs from bound source')
    require('FAILURES!!!' not in summary and 'INSTRUMENTATION_FAILED' not in summary
            and 'TestRunner: failed:' not in runner, 'SafariUiTest log contains a failure')
    records = re.findall(r'TestRunner: (started|finished): ([A-Za-z_][A-Za-z_0-9]*)\('
                         + re.escape(TEST_CLASS) + r'\)[ \t]*$', runner, re.M)
    require(Counter(name for state, name in records if state == 'started') == Counter(names)
            and Counter(name for state, name in records if state == 'finished') == Counter(names),
            'SafariUiTest started/finished methods differ from bound source')
    for name in names:
        require([state for state, observed in records if observed == name] == ['started', 'finished'],
                'SafariUiTest method lifecycle is out of order: ' + name)
    return dict(expectedCount=expected, observedCount=int(counts[0]), sourceGitBlob=contract['gitBlob'],
                methodLifecycleVerified=True, pixelHandoffTestVerified=PIXEL_TEST in names)


def self_test():
    checks = 0
    def good(fn):
        nonlocal checks
        fn(); checks += 1
    def bad(fn):
        nonlocal checks
        try: fn()
        except ValueError: checks += 1; return
        raise AssertionError('Invalid Safari fixture was accepted')
    source = 'class SafariUiTest {\n @Test\n fun a() {}\n @Test\n fun ' + PIXEL_TEST + '() {}\n}'
    names = names_from_source(source)
    good(lambda: require(names == ['a', PIXEL_TEST], 'Method parser fixture differs'))
    decorated = source + '\n/* @Test\nfun fake() {} /* nested */ */\nval s="""\n@Test\nfun other() {}\n"""'
    good(lambda: require(names_from_source(decorated) == names, 'Comments or raw strings counted as tests'))
    for altered in (source.replace('fun a()', 'fun ' + PIXEL_TEST + '()'), source.replace('fun a()', 'suspend fun a()'),
                    'class Other {}', source + '\n/* unfinished'):
        bad(lambda altered=altered: names_from_source(altered))
    def contract(count):
        methods = ['m' + str(i) for i in range(count)]
        if count == 33: methods[-1] = PIXEL_TEST
        return dict(methods=methods, expectedCount=count, gitBlob='a' * 40)
    def logs(c):
        return (f'OK ({c["expectedCount"]} tests)\n', '\n'.join(
            '01-01 I TestRunner: ' + state + ': ' + name + '(' + TEST_CLASS + ')'
            for name in c['methods'] for state in ('started', 'finished')))
    old, new = contract(32), contract(33)
    old_log, old_runner = logs(old)
    summary, runner = logs(new)
    good(lambda: verify_execution(old_log, old_runner, old))
    good(lambda: verify_execution(summary, runner, new))
    bad(lambda: verify_execution(old_log, old_runner, new))
    bad(lambda: verify_execution(summary, runner, old))
    bad(lambda: verify_execution(summary.replace('33', '32'), runner, new))
    bad(lambda: verify_execution(summary.replace('33', '34'), runner, new))
    bad(lambda: verify_execution(summary + summary, runner, new))
    bad(lambda: verify_execution(summary, runner.replace(PIXEL_TEST, 'unexpectedMethod'), new))
    bad(lambda: verify_execution(summary, runner.rsplit('\n', 1)[0], new))
    bad(lambda: verify_execution(summary, runner + '\n' + runner, new))
    bad(lambda: verify_execution(summary, '\n'.join(reversed(runner.splitlines())), new))
    bad(lambda: verify_execution(summary + 'FAILURES!!!', runner, new))
    bad(lambda: verify_execution(summary, runner + '\nTestRunner: failed: synthetic', new))
    good(lambda: require(verify_execution(summary, runner, new)['pixelHandoffTestVerified'], 'Pixel test was not verified'))
    good(lambda: require(not verify_execution(old_log, old_runner, old)['pixelHandoffTestVerified'], 'Old revision gained a nonexistent test'))
    print(f'PASS {checks} in-memory Safari source/count/lifecycle checks; no files, network or credentials accessed')


if __name__ == '__main__':
    import sys
    require(sys.argv[1:] == ['--self-test'], 'Use --self-test; validators import this helper')
    self_test()
