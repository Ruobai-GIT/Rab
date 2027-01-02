"""Prepare final release notes from successful, matching GitHub evidence only.

Usage: prepare-onboarding-release.py BUILD_RUN UPGRADE_RUN REVISION
Read a GitHub token from stdin. All remote requests use GET. This helper writes
only BUILD_RUN/release/release.md and never builds, publishes, or installs.
"""
from pathlib import Path
import hashlib
import json
import re
import struct
import sys
import tempfile
import urllib.error
import urllib.request
import zipfile


BASE = Path(__file__).resolve().parent
SLUG = 'Ruobai-GIT/Rab'
API = 'https://api.github.com/repos/' + SLUG
WEB = 'https://github.com/' + SLUG
CERT = '4733acb721a44b28029cadd6dfafb26e8d98f8930136ab95eb0cecb28a498609'
PRIOR_RUN = 52472956947
PRIOR_VERSION = '0.2.85'
PRIOR_CODE = 20085
PRIOR_SIZE = 26795608
PRIOR_SHA = 'a90860fefa49e5ed93a7faff792b8a5044bd63a753da6dfbbc0eb7bf79003240'
VAULT_KEYS = ('auth', 'encrypted', 'originBound', 'fill', 'update', 'locked',
              'tamperRetained', 'missingKeyRetained', 'fixtureRestored',
              'credentialOnly', 'cancelledCleanly', 'retry', 'reopened', 'updatedReopened')
AUTOFILL_KEYS = ('suggestion', 'prompt', 'declined', 'restored')


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read(path):
    return json.loads(path.read_text('utf-8-sig'))


def digest(path):
    with path.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def fields(text):
    return dict(line.split('=', 1) for line in text.splitlines() if '=' in line)


def validate_ime_handoff(report, animated):
    assert report['animated'] == ('true' if animated else 'false')
    assert report['policyCases'] == '16'
    if not animated:
        return report
    for key in ('requestedDuringHide', 'showAccepted', 'requestFocused', 'webFocused', 'webKeyboardResized'):
        assert report[key] == 'true', (key, report[key])
    assert 0 < int(report['requestHeight']) < int(report['initialHeight'])
    heights = json.loads(report['heights'])
    assert isinstance(heights, list) and heights
    assert all(type(height) is int and height >= 0 for height in heights)
    assert int(report['minHeight']) == min(heights)
    assert report['reachedZero'] == ('true' if 0 in heights else 'false')
    assert int(report['webTop']) == int(report['webOrigin'])
    bottom, bar_top = int(report['webBottom']), float(report['barTop'])
    keyboard, window = int(report['keyboardHeight']), int(report['windowHeight'])
    assert keyboard > 0 and abs(bottom - bar_top) <= 2
    assert bottom < window - keyboard
    return report


def workflow(info, run_id, revision, filename):
    require(str(info['id']) == str(run_id), 'Workflow ID differs from the requested run')
    require(info['head_sha'] == revision and info['head_branch'] == 'feat/safari-ui',
            'Workflow revision or branch differs from the requested candidate')
    require(info['status'] == 'completed' and info['conclusion'] == 'success',
            'Both workflows must finish successfully before notes are generated')
    require(info['event'] == 'workflow_dispatch', 'Unexpected workflow event')
    require(info['path'] == '.github/workflows/' + filename, 'Unexpected workflow path')
    require(info['html_url'] == WEB + '/actions/runs/' + str(run_id), 'Unexpected workflow URL')


def artifact_record(root, records, name=None, expected_digest=None):
    matches = [entry for entry in records
               if (name is None or entry['name'] == name)
               and (expected_digest is None or entry['digest'] == expected_digest)]
    require(len(matches) == 1, 'Artifact must have one matching verified record')
    record = matches[0]
    require(re.fullmatch(r'[A-Za-z0-9_-]+', record['name']) is not None, 'Invalid artifact name')
    archive = root / (record['name'] + '.zip')
    require(archive.stat().st_size == record['size_in_bytes'], 'Artifact ZIP size differs')
    require('sha256:' + digest(archive) == record['digest'], 'Artifact ZIP digest differs')
    return archive


def validate_package(package, root, run_id, revision, info, artifacts):
    build, arm64, prior, sizes = (package[key] for key in ('build', 'arm64', 'prior', 'sizes'))
    require(re.fullmatch(r'0[.]2[.][0-9]+', build['version']) is not None, 'Invalid version')
    require(build['version'] == '0.2.' + str(info['run_number']), 'Version differs from workflow run number')
    require(build['code'] == 20000 + info['run_number'] and build['code'] > PRIOR_CODE,
            'Version code is incompatible with the upgrade baseline')
    require(prior['version'] == PRIOR_VERSION and prior['code'] == PRIOR_CODE
            and prior['run'] == PRIOR_RUN and prior['sha256'] == PRIOR_SHA
            and prior['size'] == PRIOR_SIZE and prior['signer'] == CERT
            and prior['package'] == 'dev.m0browser', 'Unexpected prior published package')
    require(sizes['baseline'] == {'version': PRIOR_VERSION, 'bytes': PRIOR_SIZE}, 'Unexpected size baseline')
    require(len(sizes['apks']) == 2, 'Expected exactly two APK size records')
    records = {item['file']: item for item in sizes['apks']}
    require(set(records) == {'android-app-release.apk', 'android-app-arm64-release.apk'},
            'APK size records do not match the two release variants')
    archive = artifact_record(root, artifacts, name='m0-apks', expected_digest=build['artifactDigest'])
    with zipfile.ZipFile(archive) as source:
        for key, original, abi in (('build', 'android-app-release.apk', ['arm64-v8a', 'x86_64']),
                                   ('arm64', 'android-app-arm64-release.apk', ['arm64-v8a'])):
            record = package[key]
            require(record['name'] == 'Rab' and record['package'] == 'dev.m0browser', 'Package identity differs')
            require(record['version'] == build['version'] and record['code'] == build['code'], 'APK versions differ')
            require(record['run'] == int(run_id) and record['commit'] == revision, 'APK evidence has another revision')
            require(record['signer'] == CERT and record['aligned16k'] is True and record['abi'] == abi,
                    'APK signing, alignment or ABI checks are incomplete')
            require(re.fullmatch(r'[a-f0-9]{64}', record['sha256']) is not None, 'Invalid APK hash')
            path = root / 'm0-apks' / original
            require(type(record['size']) is int and 0 < record['size'] < PRIOR_SIZE, 'Invalid APK size')
            require(path.stat().st_size == record['size'] and digest(path) == record['sha256'],
                    'Actual APK differs from verified package metadata')
            require(source.getinfo(original).file_size == record['size'], 'Archived APK size differs')
            with source.open(original) as stream:
                require(hashlib.file_digest(stream, 'sha256').hexdigest() == record['sha256'],
                        'Archived APK digest differs')
            size = records[original]
            require(size['bytes'] == record['size'] and size['reduction_percent'] == round(100 * (1 - record['size'] / PRIOR_SIZE), 2),
                    'Size reduction differs from actual APK bytes')
    require(arm64['size'] < build['size'], 'ARM64 APK must be smaller than the universal variant')


def validate_acceptance(report, root, run_id, revision, animated, artifacts):
    require(str(report['run']) == str(run_id) and report['revision'] == revision, 'Acceptance revision differs')
    require(report['url'] == WEB + '/actions/runs/' + str(run_id), 'Acceptance workflow URL differs')
    require(set(report['suites']) == {'29', '35', '36'}, 'All three Android API suites are required')
    for api, suite in report['suites'].items():
        require(suite['api'] == int(api) and suite['animation'] is animated, 'Suite API or animation mode differs')
        require(suite['pageSize'] == (16384 if api == '36' else 4096), 'Unexpected emulator page size')
        require(type(suite['tests']) is int and suite['tests'] > 0, 'Invalid test count')
        counts = suite['counts']
        require(isinstance(counts, dict) and counts and all(type(n) is int and n > 0 for n in counts.values()),
                'Per-class test counts are required')
        require(sum(counts.values()) == suite['tests'], 'Suite test count differs from per-class total')
        require(counts.get('RabPasswordVaultTest') == 4, 'Password vault unit checks are incomplete')
        archive = artifact_record(root, artifacts, expected_digest=suite['artifact'])
        require('api' + api + '_' in archive.stem, 'Artifact API differs from suite')
        with zipfile.ZipFile(archive) as source:
            summary = json.loads(source.read('suite-summary.json'))
            require(summary['result'] == 'PASS' and summary['failureCount'] == 0, 'Raw suite summary did not pass')
            for klass, count in counts.items():
                text = source.read('instrument-' + klass + '.log').decode('utf8', 'replace')
                match = re.search(r'^OK \((\d+) tests?\)', text, re.M)
                require(match is not None and int(match[1]) == count and 'FAILURES!!!' not in text,
                        'Raw instrumented test count differs')
            if api == '35':
                require(counts.get('EmulatorPasswordVaultTest') == 1, 'Password vault system check is missing')
                vault_log = source.read('instrument-EmulatorPasswordVaultTest.log').decode('utf8', 'replace')
                require('rabVaultSave=credentialOnly=true cancelledCleanly=true retry=true reopened=true updatedReopened=true' in vault_log,
                        'Password vault cancellation, retry or reopen check is missing')
                if animated:
                    for name in ('18-intro-before-recreate', '18-intro-after-recreate',
                                 '18-intro-before-ready', '18-intro-ready', '18-intro-double-tap',
                                 '19-double-back-start', '19-double-back-finished'):
                        image = source.read('device-info/welcome-' + name + '.png')
                        require(len(image) > 1000 and image[:8] == bytes((137, 80, 78, 71, 13, 10, 26, 10))
                                and struct.unpack('>II', image[16:24]) == (1080, 2400),
                                'New onboarding regression screenshot is missing or invalid')
                raw = fields(source.read('device-info/address-ime-handoff.txt').decode('utf8'))
                require(raw == suite['imeHandoff'], 'IME acceptance differs from the archived report')
                validate_ime_handoff(raw, animated)
                if animated and 'requestPreviousHeight' in raw:
                    require(int(raw['requestHeight']) < int(raw['requestPreviousHeight']),
                            'IME show request was not made on a shrinking frame')
    suite35 = report['suites']['35']
    require(all(suite35['localVault'].get(key) is True for key in VAULT_KEYS), 'Password vault checks are incomplete')
    require(all(suite35['systemAutofill'].get(key) is True for key in AUTOFILL_KEYS), 'System autofill checks are incomplete')
    require(all(suite35['addressKeyboard'].get(key) is True
                for key in ('backHeightStable', 'webKeyboardResized', 'restored')),
            'Address keyboard regression checks are incomplete')
    require(report['tests'] == sum(suite['tests'] for suite in report['suites'].values())
            and report['tests'] >= 376, 'Acceptance total is incomplete or inconsistent')
    return report


def validate_upgrade(upgrade, package):
    require(str(upgrade['source_run']) == str(PRIOR_RUN), 'Upgrade did not start from the published baseline')
    require(int(upgrade['before_version_code']) == PRIOR_CODE
            and int(upgrade['after_version_code']) == package['build']['code'], 'Upgrade version code differs')
    require(upgrade['before_sha256'] == PRIOR_SHA and upgrade['after_sha256'] == package['build']['sha256'],
            'Upgrade APK hashes differ')
    require(re.fullmatch(r'uid:[0-9]+', upgrade['before_uid']) is not None
            and upgrade['before_uid'] == upgrade['after_uid'], 'Upgrade did not preserve the app UID')
    require(upgrade['cookie'] is True and upgrade['privateProfileChanged'] is True,
            'Upgrade profile or normal Cookie checks are incomplete')


def render(package, primary, upgrade, revision, build_run, upgrade_run):
    build, arm64 = package['build'], package['arm64']
    version = build['version']
    sizes = {item['file']: item for item in package['sizes']['apks']}
    rows = []
    checksums = []
    for record, original, suffix, label in (
            (build, 'android-app-release.apk', 'release', '通用 arm64-v8a / x86_64'),
            (arm64, 'android-app-arm64-release.apk', 'arm64-release', 'ARM64 arm64-v8a')):
        name = f'Rab-{version}-{suffix}.apk'
        rows.append(f"| {label} | `{name}` | {record['size']:,} | {record['size'] / 1048576:.2f} | {sizes[original]['reduction_percent']:.2f}% |")
        checksums.append(record['sha256'] + '  ' + name)
    tests = '\n'.join(
        f"| API {api} | {primary['suites'][api]['tests']} | {upgrade['suites'][api]['tests']} |"
        for api in ('29', '35', '36'))
    ime = primary['suites']['35']['imeHandoff']
    heights = json.loads(ime['heights'])
    zero = '采样中出现零高度' if ime['reachedZero'] == 'true' else '此次采样未出现零高度'
    return f"""# Rab {version}

ARM64 手机请选择附件中以 `-arm64-release.apk` 结尾的安装包。x86_64 设备请使用通用包。同签名旧版可直接覆盖更新，请保留原应用和数据。

## 本版更新

- **保存账号密码**　Android 11 及以上改用系统锁屏 PIN、图案或密码，避免指纹或人脸验证通过后密钥仍被锁定。Android 10 沿用原系统确认界面。
- **取消和重试**　取消系统验证后，窗口会提示“尚未保存”。只要仍在原网站、原标签，且提示未过期，就可以再点“保存”。点“暂不保存”会关闭提示，原有记录保持不变。写入后，Rab 会重新打开文件，核对完整密文后才显示保存成功。网页加载进度不再覆盖保存提示。
- **欢迎引导**　视角轻轻跟随紫色指针，再回到玻璃罗盘中央，指针减速落入字母 R。开场约 1.76 秒，约 1.49 秒后可操作。切换步骤时标题先换，说明稍后跟上。中途返回时，文字和“暂不设置”按钮沿原路径退回。
- **选色卡**　修复转场中卡片下沿被裁切的问题。去掉透过玻璃的矩形阴影，保留圆角高光。空间充足时整张卡片浮现，短屏仍可滚动查看。

打开 **页面菜单 → 更多 → 查看欢迎引导** 可重播动画，原有标签页会保留。关闭系统动画时直接显示完整欢迎页。

<details>
<summary>本机密码库、系统验证与用户脚本说明</summary>

## 本机密码库

打开 **页面菜单 → 更多 → 账号与密码 → 解锁密码库** 可查看已保存的账号。密码库继续使用 Android Keystore 管理的 AES-256-GCM 密钥，加密保存账号、网站来源和密码。沿用 0.2.102 的密钥别名、密钥参数和密文格式。在一台单独的 Android 15 模拟器上，测试用 0.2.102 正式版写入合成账号，覆盖安装本版通用包后，用临时锁屏 PIN 重新验证，成功读回原网站、账号和密码。升级前后应用 UID、完整密文和记录标识一致。填入前会再次检查当前 HTTPS 网站来源和文档。

为调用 Android 11 及以上的系统验证窗口，应用新增普通权限 `USE_BIOMETRIC`。在这些系统上，密码库只请求锁屏 PIN、图案或密码，并核对系统返回的验证类型。Rab 不接触锁屏凭据、指纹或人脸数据。

解锁状态在 30 秒超时、进入后台、切换标签或销毁时清除。密码窗口启用防截屏，涉及密码操作的网页跳过缩略图与 WebView 状态缓存。密码库仅保存在本机，暂无云同步、导出或恢复功能。卸载、清除应用数据、重置设备或密钥失效可能导致凭据无法恢复。密文损坏或密钥丢失时保留已有文件并提示错误。

## 用户脚本

内置 Tampermonkey 兼容语法子集。可导入 `.user.js` 或粘贴源码，安装后默认停用，需明确授权准确的 HTTPS 网站来源，再刷新网页运行。支持 `@match`、`@exclude-match`、页面加载后的 `document-end` / `document-idle`，以及 `@grant none` / `GM_addStyle`。

当前未集成官方 Tampermonkey 程序。完整 GM 接口、Chrome 扩展、外部脚本依赖、自动安装及更新暂不支持。脚本在网页环境运行，可读取和修改页面，也可读取用户输入或填入的密码，并使用网页网络能力。请只安装可信脚本。脚本没有 Android 或密码库读取桥接接口。

</details>

## 安装包

| 变体 | 文件 | 字节 | MiB | 较 0.2.85 通用包减少 |
| --- | --- | ---: | ---: | ---: |
{chr(10).join(rows)}

对比基线为 0.2.85 通用包的 {PRIOR_SIZE:,} 字节。以上衡量 APK 下载大小，安装后 DEX 解压仍占用空间。两个 APK 均保持包名 `dev.m0browser`、原签名和 16 KB 对齐。ARM64 包已核对静态内容、签名、对齐和 ABI，尚未进行 ARM64 硬件实测。

SHA-256 校验值如下。发布附件包含对应的 `.sha256` 文件。

```text
{chr(10).join(checksums)}
```

<details>
<summary>GitHub Actions 验收结果与测试范围</summary>

## 云端验收

修订 `{revision}`。

- [常规构建与有动画回归 {build_run}]({WEB}/actions/runs/{build_run})
- [覆盖升级与无动画复测 {upgrade_run}]({WEB}/actions/runs/{upgrade_run})

| 环境 | 有动画测试次数 | 无动画复测次数 |
| --- | ---: | ---: |
{tests}
| 合计 | {primary['tests']} | {upgrade['tests']} |

两轮累计 {primary['tests'] + upgrade['tests']} 次仪器测试，全部通过。另有 35 项 Rust 测试与 Clippy 检查通过。覆盖升级只在 API 35 完成，API 29 与 API 36 的无动画复测未执行覆盖升级。API 36 同时检查 16 KB 页大小。

另在 Android 15 模拟器上完成一次密码库覆盖升级测试，旧版写入与新版读回两个阶段均未计入上表。两个阶段都确认密码库重新锁定，测试结束后已撤销模拟器的临时锁屏。报告见常规构建中的 <code>m0-vault-upgrade</code>。

API 35 模拟器在系统验证窗口取消后确认没有写入，再从原提示重试，使用测试 PIN 保存。手动调出保存提示再点“暂不保存”后，已保存文件的密文保持不变。测试核对了密钥的锁屏凭据限制，并用新的密码库实例重新打开文件，解密核对网站、账号和密码。更新密码后，测试再次锁定并解锁密码库，确认读回更新后的密码。另检查了密文、来源匹配、填入、文件损坏或密钥缺失时保留原文件、系统自动填充和测试后恢复设置。本轮未在实体设备上测试指纹或人脸验证。

欢迎页按显示尺寸解码图标，切换步骤时复用文字布局。指针、罗盘和文字各自就位后，对应图层停止随开场时钟刷新。新旧文字错开淡出和淡入，减少重影。回归测试在 201 个进度点检查说明文字的交接，并在 API 35 竖屏截图环境中检查前进及中途返回时选色卡的可见高度与边界。

引导回归检查两套文字的完整宽度、裁切与交接。进入默认浏览器步骤时，点击后尚未推进动画的零帧及首个采样均严格要求标题、说明和按钮各有一条非空无障碍文案。快速连续两次返回的每次点击后及逐帧采样也执行相同检查，并保留按钮真实触摸、开场中途重建、按钮开放时机、按压取消、途中返回、默认浏览器取消与标签保留。API 35 的逐帧截图使用 Compose 测试时钟。

API 35 另按正常速度记录冷启动与同进程重播。有效重播要求系统报告 `WARM`、进程不变、窗口重建，并在 Rab 窗口确认欢迎标题。至少要采到两帧，其中一帧须为普通绘制帧。样本是否有效见 `welcome-replay-check.txt`。

0.2.109 在云端 API 35 模拟器上使用 Lavapipe 软件渲染。系统将冷启动的 4 个已完成帧和重播的 9 个已完成帧全部判为卡顿。冷启动另有 1 帧缺少完成时间，未计入耗时统计。截图与模拟器绘帧结果均不能代表 ARM64 真机帧率。

地址键盘归属判断穷举四个布尔输入的 16 种组合，两轮均通过。原有取消及返回退出地址编辑时网页高度不变、随后普通网页输入正常调整高度的检查保留。有动画回归在 IME 收起且仍为正高度的下降帧请求重新显示，初始高度 {ime['initialHeight']} px，请求高度 {ime['requestHeight']} px。系统接受请求，WebView 原生焦点检查通过。

最终网页顶部 {ime['webTop']} px，与初始顶部位置 {ime['webOrigin']} px 一致。网页底部 {ime['webBottom']} px，底栏顶部 {float(ime['barTop']):g} px，键盘高度 {ime['keyboardHeight']} px，窗口高度 {ime['windowHeight']} px，最终网页键盘布局检查通过。实际高度序列为 `{json.dumps(heights)}`，最低 {ime['minHeight']} px，{zero}。平台在中断并重启 IME 动画时可能派发零高度，本次验收不承诺全程正高度或无缝反转。此项验证原生输入交接，用户点击命中另由常规网页输入回归覆盖。

覆盖升级从正式版 0.2.85 开始，使用相同包名和签名，安装后 UID 与普通 Cookie 保留，无痕配置按生命周期更新。所有应用构建和模拟器测试均在 GitHub Actions 执行。

</details>
"""


def fetch(token, path):
    request = urllib.request.Request(API + path, headers={
        'Authorization': 'Bearer ' + token, 'User-Agent': 'Rab-release-notes-verification',
        'Accept': 'application/vnd.github+json'}, method='GET')
    try:
        with urllib.request.urlopen(request, timeout=90) as response:
            return json.load(response)
    except urllib.error.HTTPError as error:
        raise ValueError(f'GitHub GET failed with HTTP {error.code}') from None
    except (OSError, urllib.error.URLError):
        raise ValueError('GitHub GET could not verify the current workflow status') from None


def prepare(build_run, upgrade_run, revision, token):
    require(build_run.isdigit() and upgrade_run.isdigit() and build_run != upgrade_run, 'Invalid workflow IDs')
    require(re.fullmatch(r'[a-f0-9]{40}', revision) is not None, 'Expected a complete commit SHA')
    require(bool(token), 'A GitHub token is required on stdin for live read-only verification')
    roots = (BASE / build_run, BASE / upgrade_run)
    infos = [read(root / 'run.json') for root in roots]
    artifacts = [read(root / 'artifacts.json') for root in roots]
    for index, (run_id, filename) in enumerate(((build_run, 'm0.yml'), (upgrade_run, 'emulator-rerun.yml'))):
        workflow(infos[index], run_id, revision, filename)
        live = fetch(token, '/actions/runs/' + run_id)
        workflow(live, run_id, revision, filename)
        require(infos[index]['run_number'] == live['run_number'], 'Cached workflow run number differs')
        jobs = read(roots[index] / 'jobs.json')
        require(len([job for job in jobs if job['conclusion'] == 'success']) == (6 if index == 0 else 3),
                'Expected successful workflow jobs are missing')
        require(all(job['conclusion'] == 'success' or
                    (job['name'] in ('publish-preview-apk', 'camera') and job['conclusion'] == 'skipped')
                    for job in jobs), 'Workflow includes an unsuccessful job')
    require(fetch(token, '/branches/feat%2Fsafari-ui')['commit']['sha'] == revision,
            'Feature branch has advanced beyond the requested release candidate')
    package = read(roots[0] / 'package-check.json')
    validate_package(package, roots[0], build_run, revision, infos[0], artifacts[0])
    reports = [validate_acceptance(read(root / 'acceptance-rab.json'), root, run_id, revision, index == 0, artifacts[index])
               for index, (root, run_id) in enumerate(zip(roots, (build_run, upgrade_run)))]
    validate_upgrade(reports[1]['upgrade'], package)
    from rab_upgrade_evidence import verify
    require(verify(roots[0]) == reports[0]['vaultUpgrade'], 'Vault upgrade evidence differs')
    text = render(package, reports[0], reports[1], revision, build_run, upgrade_run)
    require(all(value in text for value in (revision, build_run, upgrade_run, PRIOR_VERSION,
            package['build']['sha256'], package['arm64']['sha256'])), 'Release notes omit required evidence')
    require(not any(value in text for value in ('C:/', 'D:/', 'Administrator', '@VERSION@')),
            'Release notes include a local path or placeholder')
    destination = roots[0] / 'release'
    destination.mkdir(exist_ok=True)
    output = destination / 'release.md'
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode='w', encoding='utf8', newline='\n',
                                         dir=destination, prefix='release.', suffix='.tmp', delete=False) as handle:
            temporary = Path(handle.name)
            handle.write(text)
        temporary.replace(output)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)
    print('Prepared verified release notes', package['build']['version'], build_run, upgrade_run, revision)
    return output


def main():
    require(len(sys.argv) == 4, 'Usage: prepare-onboarding-release.py BUILD_RUN UPGRADE_RUN REVISION')
    prepare(*sys.argv[1:], token=sys.stdin.readline().strip())


if __name__ == '__main__':
    try:
        main()
    except (AssertionError, KeyError, ValueError, OSError, zipfile.BadZipFile) as error:
        raise SystemExit('Release notes were not generated. ' + str(error)) from None
