"""Synchronize only README, documentation and synthetic screenshots after release."""
from pathlib import Path
import base64
import hashlib
import importlib.util
import json
import os
import re
import sys
import zipfile
from rab_cloud import BASE, REPO, api, credential as git_credential

if not __debug__:
    raise RuntimeError('Homepage verification requires Python assertions.')

spec = importlib.util.spec_from_file_location('home_evidence', BASE / 'sync-onboarding-homepage.py')
evidence = importlib.util.module_from_spec(spec)
spec.loader.exec_module(evidence)

DOCS = (*evidence.DOCS, 'docs/audits/tab-motion.md')
motion_spec = importlib.util.spec_from_file_location('motion_release_evidence', BASE / 'prepare-motion-release.py')
motion = importlib.util.module_from_spec(motion_spec)
motion_spec.loader.exec_module(motion)
OTHER_CARD_SOURCE = 'device-info/motion-40-other-02.png'
OTHER_CARD_OUTPUT = 'tabs-other-card-preview.png'
MOTION_SHOTS = (
    ('device-info/motion-69-reference-section-pressed.png', 'section-lens-pressed.png',
     '按住时浮起的栏目玻璃镜片'),
    ('device-info/motion-71-home-scrolled-parked.png', 'pinch-home-content.png',
     '保留滚动后起始页内容的终卡'),
)


def credential():
    token = os.environ.get('RAB_GITHUB_TOKEN')
    if token is None:
        return git_credential()
    if not token or token != token.strip() or any(c in token for c in '\r\n'):
        raise RuntimeError('Invalid GitHub credential environment value')
    return token


def current_readme(text, version, revision, build_run, rerun, reports, shots_dir):
    total = reports[build_run]['tests'] + reports[rerun]['tests']
    text = text.replace('0.2.112', version)
    text, count = re.subn(r'^本版打磨标签手势与连续底栏玻璃[^\n]*',
        f'本版调整起始页顶部玻璃镜片、双指浮卡落位与页面内容交接，并修复拖动排序时的视口跳动。'
        f'GitHub Actions 在 API 29、35、36 的有动画与无动画环境共通过 {total} 次仪器测试；'
        f'未测 ARM64 真机帧率。[发布说明与校验文件]({evidence.WEB}/releases/tag/v{version})'
        '列出安装包、修订和验收记录。', text, flags=re.M)
    assert count == 1, 'Expected one previous release summary'
    paragraph = (
        '顶部镜片按住时浮起，下缘可以超出固定轨道；经过图标时，只对镜片内的部分作局部变形。'
        '拖动期间保留原栏目，松手后内容在原位淡换。双指捏合可停在小于最终卡片的悬浮预览，'
        '松手确认后从当前位置连续放大并落入对应卡片，取消时沿手势路径回页。'
        '当前普通起始页的终卡复用内存中的实际绘制层，保留常访问、最近访问、当前栏目和滚动位置。'
        '拖动排序在新顺序完成组合后固定原网格视口，避免邻卡补位时整行跳动。'
        f'同一修订 `{revision}` 已完成[有动画验收]({evidence.WEB}/actions/runs/{build_run})与'
        f'[无动画及覆盖升级复测]({evidence.WEB}/actions/runs/{rerun})。')
    text, count = re.subn(r'^当前分支继续对照参考录屏调整顶部镜片与双指动画。[^\n]*',
                         paragraph, text, flags=re.M)
    assert count == 1, 'Expected one obsolete candidate paragraph'
    visuals = '\n\n<p align="center">\n' + '\n'.join(
        f'  <img src="{shots_dir}/{output}" width="36%" alt="{alt}">'
        for _, output, alt in MOTION_SHOTS) + (
        '\n</p>\n\n左图为栏目镜片按住状态，右图为滚动后的起始页落入终卡。'
        '图片均来自本版 API 35 合成测试；静态截图不能表示动画连续性或真机帧率。')
    text = text.replace(paragraph, paragraph + visuals, 1)
    intro = (f'\n当前正式版为 [Rab {version}]({evidence.WEB}/releases/tag/v{version})。'
             '本版调整顶部镜片、双指浮卡落位、页面内容交接与排序视口。\n\n'
             f'[有动画验收]({evidence.WEB}/actions/runs/{build_run})和'
             f'[关闭动画与覆盖升级复测]({evidence.WEB}/actions/runs/{rerun})'
             f'共通过 {total} 次仪器测试。测试使用云端 x86_64 模拟器，'
             '逐帧截图采用受控时钟，尚未进行 ARM64 真机流畅度测试。'
             f'应用源码请使用[发布标签]({evidence.WEB}/tree/v{version})或开发分支。'
             '主页分支仅同步文档和合成测试截图。\n')
    assert text.startswith('# Rab\n')
    text = text.replace('# Rab\n', '# Rab\n' + intro, 1)
    assert '0.2.112' not in text and '候选 0.2.121' not in text and '仍须重新完成' not in text
    assert str(total) + ' 次仪器测试' in text
    return text


def current_motion_audit(raw, version):
    text = raw.decode('utf8')
    replacements = (
        ('这些修改尚待新一轮云端截图验证。', '本版同修订的云端验证与取证结果见下文。'),
        ('当前源码据此调整页面预览比例、内容交接和镜片绘制，发布仍暂缓。',
         '后续源码据此调整页面预览比例、内容交接和镜片绘制；本版验收结果见下文。'),
        ('保留原测试手势和 5 像素位置断言，等待重新验收。',
         '保留原测试手势和 5 像素位置断言；本版同修订两轮回归结果见下文。'),
        ('0.2.121 因此被暂缓发布，当前正式版仍为 0.2.112。',
         f'0.2.121 因此被暂缓发布；当前正式版为 {version}。'),
        ('以下检查必须以修正后最终同一修订的 GitHub Actions 产物为准。新版尚未完成完整云端与视觉验收；既有运行的通过不自动覆盖后续改动。',
         '以下检查以本版最终同一修订的 GitHub Actions 产物为准，具体运行与结果见下文。既有运行的通过不自动覆盖后续改动。'),
    )
    for old, new in replacements:
        assert text.count(old) == 1, ('Expected one audit status statement', old)
        text = text.replace(old, new, 1)
    return text.encode('utf8')


def bound_screenshots(root, artifact_digest, revision, build_run):
    artifacts = evidence.read(root / 'artifacts.json')
    record, = [a for a in artifacts if a['digest'] == artifact_digest]
    assert record['name'] == 'm0-test-results-api35_x86_64_full_suite'
    assert record['workflow_run']['head_sha'] == revision
    assert record['workflow_run']['id'] == int(build_run)
    assert not record['expired']
    archive = root / (record['name'] + '.zip')
    assert archive.stat().st_size == record['size_in_bytes']
    with archive.open('rb') as stream:
        assert 'sha256:' + hashlib.file_digest(stream, 'sha256').hexdigest() == record['digest']
    shots = [('device-info/' + name, output) for name, output, _ in evidence.SHOTS]
    shots += [(OTHER_CARD_SOURCE, OTHER_CARD_OUTPUT)]
    shots += [(name, output) for name, output, _ in MOTION_SHOTS]
    images, binding = {}, []
    with zipfile.ZipFile(archive) as source:
        for filename, output in shots:
            assert source.namelist().count(filename) == 1
            raw = source.read(filename)
            expected = {'device-info/download-02-progress.png': (1080, 1649),
                        'device-info/rab-extensions.png': (840, 2209)}.get(filename, (1080, 2400))
            evidence.png(raw, expected)
            images[output] = raw
            binding.append({'source': filename, 'output': output, 'bytes': len(raw),
                            'sha256': evidence.digest(raw), 'artifact_id': record['id'],
                            'artifact_digest': record['digest']})
    return images, binding

def main(build_run, rerun, expected_main, mode):
    assert build_run.isdigit() and rerun.isdigit() and mode in ('prepare', 'apply', 'verify')
    root = BASE / build_run
    package = evidence.read(root / 'package-check.json')
    build = package['build']
    version, revision = build['version'], build['commit']
    tag = 'v' + version
    reports_bound = motion.verify_motion_evidence(build_run, rerun, revision)
    token = credential()
    query = lambda path, method='GET', payload=None: api(path, method, payload, token=token)
    release = query('/releases/latest')
    assert release['tag_name'] == tag and release['target_commitish'] == revision
    assert not release['draft'] and not release['prerelease']
    assert release['body'].replace('\r', '').strip() == (root / 'release/release.md').read_text('utf8').strip()
    assert query('/git/ref/tags/' + tag)['object']['sha'] == revision
    reports = {}
    for rid in (build_run, rerun):
        run = query('/actions/runs/' + rid)
        assert run['conclusion'] == 'success' and run['head_sha'] == revision
        report = evidence.read(BASE / rid / 'acceptance-rab.json')
        assert report['revision'] == revision and report['tests'] >= 376
        reports[rid] = report
    chrome = evidence.read(root / 'overview-chrome-check.json')
    assert chrome['result'] == 'PASS' and chrome['revision'] == revision
    assert evidence.git('rev-parse', 'HEAD').decode().strip() == revision

    def tree(commit):
        record = query('/git/commits/' + commit)
        listing = query('/git/trees/' + record['tree']['sha'] + '?recursive=1')
        assert not listing['truncated']
        entries = {item['path']: {k: item[k] for k in ('mode', 'type', 'sha')}
                   for item in listing['tree'] if item['type'] != 'tree'}
        assert evidence.tree_sha(entries) == record['tree']['sha']
        return record, entries

    folder = root / 'homepage-motion'
    folder.mkdir(exist_ok=True)
    plan_path = folder / 'plan.json'
    shots_dir = 'docs/screenshots/' + tag
    other_card_path = shots_dir + '/' + OTHER_CARD_OUTPUT
    other_card = reports_bound[build_run]['suites']['35']['otherCard']['screenshots'][OTHER_CARD_SOURCE]
    images, screenshot_binding = bound_screenshots(
        root, reports[build_run]['suites']['35']['artifact'], revision, build_run)
    assert len(images[OTHER_CARD_OUTPUT]) == other_card['size']
    assert evidence.digest(images[OTHER_CARD_OUTPUT]) == other_card['sha256']
    evidence.png(images[OTHER_CARD_OUTPUT], (other_card['width'], other_card['height']))
    allowed = {'README.md', *DOCS, *(shots_dir + '/' + output for output in images)}
    if mode == 'prepare':
        assert query('/git/ref/heads/main')['object']['sha'] == expected_main
        old, original = tree(expected_main)
        payload = {path: evidence.git('show', revision + ':' + path) for path in DOCS}
        payload['docs/audits/tab-motion.md'] = current_motion_audit(
            payload['docs/audits/tab-motion.md'], version)
        readme = evidence.git('show', revision + ':README.md').decode('utf8')
        for _, output, _ in evidence.SHOTS:
            readme = readme.replace('docs/screenshots/' + output, shots_dir + '/' + output)
        download_test = 'android-app/src/androidTest/java/dev/m0browser/test/DownloadTest.kt'
        assert readme.count('](' + download_test + ')') == 1
        readme = readme.replace('](' + download_test + ')',
                                f']({evidence.WEB}/blob/{tag}/{download_test})')
        readme = current_readme(readme, version, revision, build_run, rerun, reports, shots_dir)
        payload['README.md'] = readme.encode('utf8')
        counts = '\n'.join(f'| API {level} | {reports[build_run]["suites"][level]["tests"]} | '
                            f'{reports[rerun]["suites"][level]["tests"]} |' for level in ('29','35','36'))
        appendix = (f'\n## {version} 已完成的云端验收\n\n修订 `{revision}`。\n\n'
                    f'[常规验收]({evidence.WEB}/actions/runs/{build_run})与'
                    f'[无动画复测]({evidence.WEB}/actions/runs/{rerun})均成功。\n\n'
                    '| 环境 | 有动画 | 无动画 |\n| --- | ---: | ---: |\n' + counts + '\n\n'
                    '两轮 API 29、35、36 的完整测试、原始日志、底栏几何及透明度记录已复核。'
                    '每套 SafariUiTest 的 33 项测试均与本修订源码和执行记录对应。'
                    '竖屏落位核对实际可见边界、完整卡片比例、释放连续性与内容交接。'
                    '排序回归保留原手势与位置断言。覆盖升级检查通过，未操作用户手机。'
                    '完整测试工件的字节数、SHA-256 和 ZIP 成员校验在云端完成。'
                    '模拟器数据不能代表真机帧率。\n\n'
                    '顶部镜片按住时浮起，跨图标时局部变形，拖动期间保留原栏目，松手后原位淡换。'
                    '小幅悬浮预览松手后连续放大落入终卡，普通起始页复用实际绘制层保留内容和滚动位置。\n\n'
                    f'![按住时浮起的栏目镜片](../screenshots/{tag}/{MOTION_SHOTS[0][1]})\n\n'
                    f'![滚动后起始页落入终卡，保留当前内容](../screenshots/{tag}/{MOTION_SHOTS[1][1]})\n\n'
                    '下图来自 API 35 有动画验收。双指仍按住未选中的合成测试卡片，'
                    '预览已延展到底栏，底栏保留玻璃外壳。原网页地址和图标在此阶段隐藏。\n\n'
                    f'![双指按住未选中的卡片时，预览延展到玻璃底栏](../screenshots/{tag}/{OTHER_CARD_OUTPUT})\n')
        payload['docs/audits/tab-motion.md'] += appendix.encode('utf8')
        for output, raw in images.items():
            payload[shots_dir + '/' + output] = raw
        assert set(payload) == allowed
        target = dict(original)
        files = []
        for path, raw in payload.items():
            assert not path.startswith(('android-app/', 'rust/', '.github/'))
            local = folder / path
            local.parent.mkdir(parents=True, exist_ok=True)
            local.write_bytes(raw)
            sha = evidence.object_sha('blob', raw)
            target[path] = {'type': 'blob', 'mode': '100644', 'sha': sha}
            files.append({'path': path, 'sha': sha, 'sha256': evidence.digest(raw), 'size': len(raw)})
        assert all(target[p] == entry for p, entry in original.items() if p not in allowed)
        evidence.save(plan_path, {'base': expected_main, 'base_tree': old['tree']['sha'],
            'revision': revision, 'version': version, 'build_run': build_run, 'rerun': rerun,
            'target_tree': evidence.tree_sha(target), 'files': files,
            'screenshots': screenshot_binding})
        print('Prepared documentation-only homepage for', version, 'files', len(files))
        return

    plan = evidence.read(plan_path)
    assert (plan['base'], plan['revision'], plan['version'], plan['build_run'], plan['rerun']) == (
        expected_main, revision, version, build_run, rerun)
    assert {f['path'] for f in plan['files']} == allowed
    assert plan['screenshots'] == screenshot_binding
    shot, = [entry for entry in plan['files'] if entry['path'] == other_card_path]
    assert shot['sha256'] == other_card['sha256'] and shot['size'] == other_card['size']
    old, original = tree(expected_main)
    assert old['tree']['sha'] == plan['base_tree']
    target = dict(original)
    for item in plan['files']:
        raw = (folder / item['path']).read_bytes()
        assert len(raw) == item['size'] and evidence.digest(raw) == item['sha256']
        assert evidence.object_sha('blob', raw) == item['sha']
        target[item['path']] = {'type': 'blob', 'mode': '100644', 'sha': item['sha']}
    assert evidence.tree_sha(target) == plan['target_tree']
    assert all(target[p] == entry for p, entry in original.items() if p not in allowed)
    current = query('/git/ref/heads/main')['object']['sha']
    if mode == 'apply' and current == expected_main:
        entries = []
        for item in plan['files']:
            raw = (folder / item['path']).read_bytes()
            blob = query('/git/blobs', 'POST', {'encoding': 'base64',
                'content': base64.b64encode(raw).decode('ascii')})
            assert blob['sha'] == item['sha']
            entries.append({'path': item['path'], 'type': 'blob', 'mode': '100644', 'sha': item['sha']})
        result = query('/git/trees', 'POST', {'base_tree': plan['base_tree'], 'tree': entries})
        assert result['sha'] == plan['target_tree']
        commit = query('/git/commits', 'POST', {'tree': result['sha'], 'parents': [expected_main],
            'message': f'docs: synchronize Rab {version} motion release and screenshots [skip ci]'})
        assert commit['tree']['sha'] == plan['target_tree']
        assert query('/git/ref/heads/main')['object']['sha'] == expected_main
        updated = query('/git/refs/heads/main', 'PATCH', {'sha': commit['sha'], 'force': False})
        assert updated['object']['sha'] == commit['sha']
        current = commit['sha']
    record, actual = tree(current)
    assert record['tree']['sha'] == plan['target_tree'] and actual == target
    assert [p['sha'] for p in record['parents']] == [expected_main]
    if mode == 'apply' and query('')['description'] != evidence.DESCRIPTION:
        query('', 'PATCH', {'description': evidence.DESCRIPTION})
    assert query('')['description'] == evidence.DESCRIPTION
    assert query('/releases/latest')['id'] == release['id']
    evidence.save(folder / 'verified.json', {'main': current, 'version': version,
        'revision': revision, 'tree': plan['target_tree'], 'files': plan['files'],
        'screenshots': screenshot_binding})
    print('Verified homepage, About and preserved application files', current)

if __name__ == '__main__':
    main(*sys.argv[1:])
