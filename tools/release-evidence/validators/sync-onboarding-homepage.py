"""Documentation-only homepage sync. prepare performs no remote writes.

Usage: sync-vault-homepage.py BUILD_RUN UPGRADE_RUN EXPECTED_MAIN prepare|apply|verify
Read the GitHub token from stdin. Use after final release publication and checks.
"""
from pathlib import Path
import base64
import hashlib
import json
import re
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
import zlib

BASE = Path(__file__).resolve().parent
REPO = BASE.parents[2] / 'rust-android-browser'
SLUG = 'Ruobai-GIT/Rab'
API = 'https://api.github.com/repos/' + SLUG
WEB = 'https://github.com/' + SLUG
DESCRIPTION = ('Rab 是一款基于 Rust、Jetpack Compose 和 WebView 的 Android 浏览器，'
               '支持玻璃界面、双指标签手势、多线程下载、扫码、主题配色、锁屏验证的本机加密密码库和按网站授权的用户脚本。')
DOCS = ('docs/user-scripts.md', 'docs/examples/reading.user.js',
        'docs/extensions/README.md', 'docs/extensions/reading.json',
        'docs/audits/onboarding-motion.md')
SHOTS = (('welcome-01-start.png', 'welcome.png', '欢迎引导与玻璃罗盘'),
         ('motion-58-web-menu.png', 'menu.png', '从按钮位置展开的玻璃菜单'),
         ('welcome-10-more.png', 'more.png', '更多功能与主题入口'),
         ('download-02-progress.png', 'downloads.png', '多线程下载进度'),
         ('rab-extensions.png', 'plugins.png', '规则插件与用户脚本'),
         ('motion-32-dark-tabs.png', 'tabs.png', '深色模式标签总览'))


def read(path):
    return json.loads(path.read_text('utf-8-sig'))


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf8')


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def object_sha(kind, raw):
    return hashlib.sha1(kind.encode() + b' ' + str(len(raw)).encode() + b'\0' + raw).hexdigest()


def git(*args):
    return subprocess.check_output(['git', '-C', str(REPO), *args])


def png(raw, expected=(1080, 2400)):
    assert raw[:8] == b'\x89PNG\r\n\x1a\n'
    offset, header, data, ended = 8, None, bytearray(), False
    while offset < len(raw):
        assert offset + 12 <= len(raw)
        length = struct.unpack('>I', raw[offset:offset + 4])[0]
        kind = raw[offset + 4:offset + 8]
        end = offset + 12 + length
        assert end <= len(raw)
        value = raw[offset + 8:end - 4]
        assert zlib.crc32(kind + value) == struct.unpack('>I', raw[end - 4:end])[0]
        assert header is not None or kind == b'IHDR'
        if kind == b'IHDR':
            assert header is None and length == 13
            header = struct.unpack('>IIBBBBB', value)
        elif kind == b'IDAT':
            data.extend(value)
        elif kind == b'IEND':
            assert not value and end == len(raw)
            ended = True
        offset = end
    assert ended and header is not None
    width, height, depth, color, compression, filtering, interlace = header
    assert (width, height) == expected
    assert depth == 8 and color in (2, 6) and (compression, filtering, interlace) == (0, 0, 0)
    row = width * (3 if color == 2 else 4) + 1
    decoder = zlib.decompressobj()
    pixels = decoder.decompress(data, row * height + 1)
    assert decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail
    assert len(pixels) == row * height and all(pixels[y * row] <= 4 for y in range(height))


def tree_sha(entries):
    """Compute a complete Git tree without writing local repository objects."""
    root = {}
    for path, item in entries.items():
        node = root
        parts = path.split('/')
        for name in parts[:-1]:
            node = node.setdefault(name, {})
        assert parts[-1] not in node
        node[parts[-1]] = (item['mode'], item['sha'])

    def walk(node):
        rows = []
        for name, value in node.items():
            is_tree = isinstance(value, dict)
            mode, sha = ('40000', walk(value)) if is_tree else value
            key = name.encode('utf8') + (b'/' if is_tree else b'')
            rows.append((key, mode.encode() + b' ' + name.encode('utf8') + b'\0' + bytes.fromhex(sha)))
        return object_sha('tree', b''.join(value for _, value in sorted(rows)))

    return walk(root)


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


def final_audit(package, reports, build_run, upgrade_run):
    """Describe the verified release from its actual acceptance records."""
    build = package['build']
    version, revision = build['version'], build['commit']
    primary, rerun = reports[build_run], reports[upgrade_run]
    for report in (primary, rerun):
        assert report['revision'] == revision and set(report['suites']) == {'29', '35', '36'}
        assert report['tests'] == sum(suite['tests'] for suite in report['suites'].values())
        assert all(report['suites']['35']['localVault'].values())
        assert all(report['suites']['35']['localVault'].get(k) is True for k in ('credentialOnly', 'cancelledCleanly', 'retry', 'reopened', 'updatedReopened'))
        assert all(report['suites']['35']['systemAutofill'].values())
    animated = validate_ime_handoff(primary['suites']['35']['imeHandoff'], True)
    quiet = validate_ime_handoff(rerun['suites']['35']['imeHandoff'], False)
    upgrade = rerun['upgrade']
    assert upgrade['before_uid'] == upgrade['after_uid'] and upgrade['cookie']
    assert upgrade['after_sha256'] == build['sha256']
    assert int(upgrade['before_version_code']) == package['prior']['code']
    assert str(upgrade['source_run']) == str(package['prior']['run'])
    rows = '\n'.join(f"| {sdk} | {primary['suites'][sdk]['tests']} | {rerun['suites'][sdk]['tests']} |"
                     for sdk in sorted(primary['suites'], key=int))
    total = primary['tests'] + rerun['tests']
    return f'''## 最终发布验收

本次发布版本为 {version}，修订为 <code>{revision}</code>。以下结果来自同一修订的[常规构建与有动画验收]({WEB}/actions/runs/{build_run})及[覆盖升级与无动画复测]({WEB}/actions/runs/{upgrade_run})。前文保留了诊断与修正时间线。

| Android API | 常规验收测试次数 | 无动画复测测试次数 |
| --- | --- | --- |
{rows}
| 合计 | {primary['tests']} | {rerun['tests']} |

两次验收合计执行 {total} 次仪器测试。API 35 有动画验收在 IME 高度由 {animated['initialHeight']} px 降至 {animated['requestHeight']} px 时，请求 WebView 原生焦点并显示键盘，系统接受了请求。报告中 requestedDuringHide=true、showAccepted=true、requestFocused=true、webFocused=true、webKeyboardResized=true，最终网页顶部保持原位，底边与底栏顶部对齐。完整平台回调采样的最小高度为 {animated['minHeight']} px，reachedZero={animated['reachedZero']}。平台取消或重新启动 IME 动画时可能报告零高度，本项保留真实采样，不要求动画全过程均为正高度。

本轮引导回归测量两份挂载的标题、说明与按钮全文，检查完整宽度、溢出、省略和裁切。步骤切换起点、首采样、快速两次返回后及逐帧检查均要求只保留一份非空的无障碍文案，并核对其内容来自已挂载的完整文字。真实触摸检查透明文字层不拦截按钮，覆盖开场约 800 ms 时重建后继续、开放阈值前后触摸、连续点击拦截及固定按钮命中区域。在暂停的 Compose 测试时钟下，重播恢复与连续点击检查在真实触摸后显式推进一个受控帧再读取语义。API 35 保留测试时钟下的对应截图及完整重播序列。

欢迎页按显示尺寸解码图标，缓存罗盘刻度的方向。视角跟随指针轻移，在指针落位前回中。指针、罗盘和文字各自就位后，对应图层停止随开场时钟刷新。切换步骤时复用文字布局，标题、说明与按钮文字错开淡出和淡入，减轻重影。仪器测试在 101 个进度点检查文字交接曲线，另在 201 个进度点核对说明文字的跟随幅度、方向与停靠位置。API 35 有动画验收在前进和中途返回的四组转场中，检查选色卡的完整高度与可见范围。

API 35 另按正常速度记录冷启动与同进程重播。有效重播要求系统报告 `WARM`、进程不变、窗口重建，并在 Rab 窗口确认欢迎标题。至少要采到两帧，其中一帧须为普通绘制帧。样本是否有效见 `welcome-replay-check.txt`。

0.2.109 在云端 API 35 模拟器上使用 Lavapipe 软件渲染。系统将冷启动的 4 个已完成帧和重播的 9 个已完成帧全部判为卡顿。冷启动另有 1 帧缺少完成时间，未计入耗时统计。截图和模拟器绘帧结果均不能代表真机帧率。

常规验收与无动画复测各检查 {animated['policyCases']} 种键盘归属策略输入组合，直接覆盖生产共用函数中编辑、界面退场、当前键盘及目标状态的判断。关闭动画的报告为 animated=false、policyCases={quiet['policyCases']}，同时保留普通网页输入、地址取消与返回布局检查。原生输入交接检查不等同于用户点击命中测试，也不代表平台提供无缝反转动画。

两轮 API 35 验收均使用临时锁屏 PIN 和合成账号。先取消系统验证，确认未写入密码库文件，再从原提示重试保存。测试核对 256 位密钥只接受锁屏凭据，用独立的密码库实例解锁并读回原账号和密码，随后检查准确来源填入。关闭手动保存提示前后的完整密文一致。更新密码后，测试再次锁定并解锁密码库，确认读回更新后的密码。密文损坏或密钥丢失时保留文件。系统自动填充另行测试。模拟器未测试厂商的指纹或人脸识别。

在一台单独的 Android 15 模拟器上，测试用 0.2.102 正式版写入合成账号，覆盖安装本版通用包后，用临时锁屏 PIN 重新验证，成功读回原网站、账号和密码。升级前后应用 UID、完整密文和记录标识一致。这是一次密码库覆盖升级测试，包含旧版写入和新版读回两个阶段，均未计入上表。报告见常规构建中的 <code>m0-vault-upgrade</code>。

为调用 Android 11 及以上的系统验证窗口，Rab 声明了普通权限 `USE_BIOMETRIC`。密码库仅请求锁屏 PIN、图案或密码。Android 10 沿用系统确认界面。三组 API 均测试了验证回调顺序、取消与迟到结果，也检查了密文截断、字节变更或末尾多出数据时能否识别写入异常。

API 35 覆盖升级从 {package['prior']['version']} 的[构建 {package['prior']['run']}]({WEB}/actions/runs/{package['prior']['run']})开始，版本代码由 {upgrade['before_version_code']} 升至 {upgrade['after_version_code']}。安装前后 UID 相同，记录为 <code>{upgrade['after_uid']}</code>，普通 Cookie 保留。

通用包为 {build['size']:,} 字节，ARM64 包为 {package['arm64']['size']:,} 字节。ARM64 包已进行内容、签名和 16 KB 对齐等静态核对，尚未进行 ARM64 真机测试。下载体积与安装后占用分别计算，压缩的 DEX 在安装时需要解压，下载体积的缩减比例不代表安装占用的同等缩减。
'''


def main():
    build_run, upgrade_run, expected_main, mode = sys.argv[1:]
    assert build_run.isdigit() and upgrade_run.isdigit() and re.fullmatch('[0-9a-f]{40}', expected_main)
    assert mode in ('prepare', 'apply', 'verify')
    token = sys.stdin.readline().strip()
    assert token

    def api(path, method='GET', value=None):
        data = None if value is None else json.dumps(value, ensure_ascii=False).encode('utf8')
        headers = {'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json',
                   'User-Agent': 'Rab-homepage-sync', 'Content-Type': 'application/json'}
        for attempt in range(3):
            try:
                with urllib.request.urlopen(urllib.request.Request(API + path, data=data, headers=headers, method=method), timeout=90) as response:
                    return json.load(response)
            except (urllib.error.HTTPError, urllib.error.URLError) as error:
                if method != 'GET' or attempt == 2:
                    code = getattr(error, 'code', 'network error')
                    raise RuntimeError(f'GitHub {method} {path} failed ({code})') from None
                time.sleep(3)

    root = BASE / build_run
    package = read(root / 'package-check.json')
    version, revision = package['build']['version'], package['build']['commit']
    assert re.fullmatch(r'0[.]2[.][0-9]+', version)
    tag = 'v' + version
    assert git('branch', '--show-current').decode().strip() == 'feat/safari-ui'
    assert not git('status', '--porcelain', '--untracked-files=no').strip()
    assert git('rev-parse', 'HEAD').decode().strip() == revision
    reports = {}
    for rid, workflow in ((build_run, 'm0.yml'), (upgrade_run, 'emulator-rerun.yml')):
        live = api('/actions/runs/' + rid)
        assert live['conclusion'] == 'success' and live['head_sha'] == revision
        assert live['head_branch'] == 'feat/safari-ui' and live['event'] == 'workflow_dispatch'
        assert live['path'].endswith('/' + workflow)
        acceptance = read(BASE / rid / 'acceptance-rab.json')
        assert acceptance['revision'] == revision and acceptance['tests'] >= 376
        assert all(acceptance['suites']['35']['localVault'].values())
        assert all(acceptance['suites']['35']['localVault'].get(k) is True for k in ('credentialOnly', 'cancelledCleanly', 'retry', 'reopened', 'updatedReopened'))
        assert all(acceptance['suites']['35']['systemAutofill'].values())
        validate_ime_handoff(acceptance['suites']['35']['imeHandoff'], rid == build_run)
        if rid == upgrade_run:
            upgrade = acceptance['upgrade']
            assert upgrade['source_run'] == '52472956947' and int(upgrade['before_version_code']) == 20085
            assert upgrade['after_sha256'] == package['build']['sha256']
            assert upgrade['before_uid'] == upgrade['after_uid'] and upgrade['cookie']
        reports[rid] = acceptance
    from rab_upgrade_evidence import verify
    assert verify(root) == reports[build_run]['vaultUpgrade']
    release = api('/releases/tags/' + tag)
    assert not release['draft'] and not release['prerelease']
    assert release['target_commitish'] == revision
    assert api('/git/ref/tags/' + tag)['object']['sha'] == revision
    assert api('/releases/latest')['id'] == release['id']
    for key, suffix in (('build', 'release'), ('arm64', 'arm64-release')):
        record = package[key]
        asset = next(a for a in release['assets'] if a['name'] == f'Rab-{version}-{suffix}.apk')
        assert asset['digest'] == 'sha256:' + record['sha256'] and asset['size'] == record['size']
    folder = root / 'homepage'
    plan_path = folder / 'plan.json'

    def commit_tree(sha):
        commit = api('/git/commits/' + sha)
        tree = api('/git/trees/' + commit['tree']['sha'] + '?recursive=1')
        assert not tree['truncated']
        entries = {item['path']: {'mode': item['mode'], 'sha': item['sha'], 'type': item['type']}
                   for item in tree['tree'] if item['type'] != 'tree'}
        assert tree_sha(entries) == commit['tree']['sha']
        return commit, entries

    if mode == 'prepare':
        assert api('/git/ref/heads/main')['object']['sha'] == expected_main
        old_commit, old_entries = commit_tree(expected_main)
        folder.mkdir(parents=True, exist_ok=True)
        payload = {path: git('show', revision + ':' + path) for path in DOCS}
        audit_path = 'docs/audits/onboarding-motion.md'
        history = payload[audit_path].decode('utf8').rstrip().replace(
            '本文不预先声明通过', '最终结果见本文末的发布验收记录')
        payload[audit_path] = (history + '\n\n' + final_audit(package, reports, build_run, upgrade_run)).encode('utf8')
        artifacts = read(root / 'artifacts.json')
        artifact = next(a for a in artifacts if 'api35_' in a['name'])
        archive = root / (artifact['name'] + '.zip')
        assert archive.stat().st_size == artifact['size_in_bytes']
        with archive.open('rb') as stream:
            assert 'sha256:' + hashlib.file_digest(stream, 'sha256').hexdigest() == artifact['digest']
        assert artifact['workflow_run']['head_sha'] == revision
        assert str(artifact['workflow_run']['id']) == build_run
        assert read(root / 'acceptance-rab.json')['suites']['35']['artifact'] == artifact['digest']
        screenshots = 'docs/screenshots/' + tag
        with zipfile.ZipFile(archive) as source:
            assert source.testzip() is None
            for original, output, _ in SHOTS:
                raw = source.read('device-info/' + original)
                # These two test captures intentionally contain only the panel.
                expected = {'download-02-progress.png': (1080, 1649),
                            'rab-extensions.png': (840, 2209)}.get(original, (1080, 2400))
                png(raw, expected)
                path = screenshots + '/' + output
                assert path not in old_entries, 'Versioned screenshots already exist in main'
                payload[path] = raw
        guide = WEB + '/blob/' + tag + '/README.md'
        link = WEB + '/releases/download/' + tag + '/'
        screenshot_rows = []
        for group in (SHOTS[:3], SHOTS[3:]):
            screenshot_rows.append('<p align="center">\n' + '\n'.join(
                f'  <img src="{screenshots}/{output}" width="30%" alt="{alt}">' for _, output, alt in group) + '\n</p>')
        apk_rows, hashes = [], []
        for key, label, suffix in (('arm64', 'ARM64 手机包', 'arm64-release'), ('build', '通用包 · ARM64 / x86_64', 'release')):
            record = package[key]
            filename = f'Rab-{version}-{suffix}.apk'
            apk_rows.append(f"| [{label}]({link}{filename}) | {record['size'] / 1048576:.2f} MiB · {record['size']:,} 字节 | [SHA-256]({link}{filename}.sha256) |")
            hashes.append(f"{record['sha256']}  {filename}")
        reductions = {entry['file']: entry['reduction_percent'] for entry in package['sizes']['apks']}
        fence = chr(96) * 3
        text = f'''# Rab

Rab 是一款面向 Android 10 及以上系统的浏览器。上滑底部地址栏或双指捏拢网页即可查看标签，在卡片上双指张开可回到网页。界面使用 Jetpack Compose，网页由系统 WebView 渲染，Rust 负责标签状态、地址解析和本地存储。

**[下载 Rab {version}]({WEB}/releases/tag/{tag})**　·　[完整使用指南]({guide})　·　[开发分支]({WEB}/tree/feat/safari-ui)　·　[全部版本]({WEB}/releases)

{chr(10).join(screenshot_rows)}

截图取自本版 GitHub Actions 的 Android 15 模拟器，依次为欢迎引导、页面菜单、更多功能、下载、插件和深色标签总览。静态截图不表示真机动画帧率。

## 安装与更新

| 安装包 | 下载体积 | 校验文件 |
| --- | --- | --- |
{chr(10).join(apk_rows)}

ARM64 手机可选择手机包。x86_64 设备和模拟器请使用通用包。两个安装包使用相同代码、资源、包名、版本和签名。包名沿用 <code>dev.m0browser</code>，同签名旧版可以直接覆盖更新。若系统提示签名冲突或版本过低，请保留原应用与数据，先核对安装包。

<details>
<summary>查看安装包 SHA-256</summary>

{fence}text
{chr(10).join(hashes)}
{fence}

</details>

## 本版更新

### 保存账号密码

Android 11 及以上现在会直接请求**锁屏 PIN、图案或密码**，避免指纹或人脸验证通过后，密码库密钥仍处于锁定状态。Android 10 沿用系统确认界面。沿用 0.2.102 的密钥别名、密钥参数和密文格式。在一台单独的 Android 15 模拟器上，测试用 0.2.102 正式版写入合成账号，覆盖安装本版通用包后，用临时锁屏 PIN 重新验证，成功读回原网站、账号和密码。升级前后应用 UID、完整密文和记录标识一致。

取消验证后，只要保存提示仍有效、网页来源未变，就可以再次点“保存”。如果验证未完成，窗口会提示“尚未保存”。点“暂不保存”会关闭提示，已有记录保持不变。Rab 会在写入后重新打开文件，核对完整密文，再提示保存成功。想查看已保存的账号，请打开**页面菜单 → 更多 → 账号与密码 → 解锁密码库**。

### 欢迎引导

视角轻轻跟随紫色指针，再回到罗盘中央。指针沿表盘减速，落进 Rab 的字母 R。开场约 1.76 秒，约 1.49 秒后就能点“继续”。已安装 Rab 的用户可以在 **页面菜单 → 更多 → 查看欢迎引导** 重播动画，原有标签页会保留。

切换步骤时，标题、说明和按钮文字错开淡出和淡入，减轻重影。选色卡整张浮现，边缘保留圆角高光，去掉透过玻璃的矩形阴影。短屏可以滚动查看。中途点返回，文字和“暂不设置”会从当前位置退回。界面重建后继续播放，关闭系统动画时直接显示完整页面。

### 下载体积

相较 0.2.85 的 26,795,608 字节，通用包下载体积减少 {reductions['android-app-release.apk']:.2f}%，ARM64 包减少 {reductions['android-app-arm64-release.apk']:.2f}%。安装时会解压 DEX，下载缩减比例不等于安装后占用的减少比例。

## 常用功能

| 功能 | 在 Rab 中操作 |
| --- | --- |
| 标签与手势 | 上滑底栏、双指捏拢或点标签按钮进入总览。长按卡片拖动排序，双指张开或点卡片返回网页。 |
| 页面菜单 | 点地址栏左侧按钮，在原位展开的玻璃菜单中扫码、下载或切换电脑模式。“更多”中可调整浏览器标识、主题、默认浏览器及其他功能。 |
| 主题与背景 | 支持纯白、纯黑等八种主题预设和自定色。起始页背景可选纯白、纯黑、跟随系统或照片，底栏独立跟随系统明暗。 |
| 多线程下载 | 在下载设置中点数字输入 1–16，支持暂停、继续与重试。服务器不支持分段时使用单连接。 |
| 语音与扫码 | 识别结果可编辑，识别服务不可用时返回键盘。扫码支持相机与相册，打开链接前需要确认。 |
| 账号与密码 | “更多 → 账号与密码”中管理本机密码库。普通 HTTPS 登录表单可询问保存，也可手动保存并在准确匹配的来源填入。系统自动填充仍有独立开关。 |
| 规则插件 | 安装舒适阅读、无图浏览或减少广告请求，也可[导入 JSON 规则](docs/extensions/README.md)。安装后默认停用，按网站授权。 |
| 用户脚本 | 在插件面板导入 .user.js 或粘贴源码。支持 @match、@exclude-match、加载后的 document-end / document-idle、@grant none 与 GM_addStyle。参阅[兼容范围与示例](docs/user-scripts.md)。 |

### 密码与脚本的边界

账号、密码和网站来源在本机使用 AES-256-GCM 加密，密钥由 Android Keystore 管理。为调用 Android 11 及以上的系统验证窗口，Rab 声明了普通权限 `USE_BIOMETRIC`。在这些系统上，密码库只请求锁屏凭据。Rab 无法读取你的锁屏 PIN、图案、密码或生物识别数据。

密码库在解锁 30 秒后、切到后台或切换标签时锁定。敏感界面禁止系统截图。密码库没有云同步、导出和恢复口令，卸载应用或系统重置密钥会失去访问能力。来源匹配、身份认证及失败保留策略见[使用指南]({guide}#账号与密码)。

用户脚本是油猴兼容子集，未集成官方 Tampermonkey，不支持完整 GM API、外部依赖、自动更新或 Chrome 扩展。脚本在网页环境执行，可以读取网页和你输入、填入的账号密码。请只授权已审查的可信脚本。脚本没有 Android 接口，也无法直接读取 Rab 加密密码库。

普通标签与历史保存在本机。无痕标签停用插件、用户脚本及网页密码填入，需要系统 WebView 支持独立配置。关闭同一会话最后一个无痕标签后提交清理，已保存到系统下载目录的文件仍会保留。[了解隐私与权限]({guide}#隐私和权限)

## 源码与验收

本版源码见 [{tag}]({WEB}/tree/{tag})，日常开发在 [feat/safari-ui]({WEB}/tree/feat/safari-ui)。默认分支 main 的应用代码继续保留[早期技术验证基线]({WEB}/blob/61969b8b71216eb6c8f43d07cea7f224fb713150/README.md)，本次主页同步仅更新文档和截图。需要构建当前应用时请使用发布标签或开发分支。

[常规验收]({WEB}/actions/runs/{build_run})与[覆盖升级复测]({WEB}/actions/runs/{upgrade_run})均来自修订 <code>{revision}</code>。GitHub Actions 完成 Android 构建及 API 29、35、36 模拟器回归。0.2.109 在开启动画和关闭动画时各通过 376 次仪器测试，共 752 次。另有 35 项 Rust 测试与 Clippy 检查通过。0.2.85 用于核对 UID、普通 Cookie 和无痕隔离。另从 0.2.102 完成一次密码库覆盖升级测试，旧版写入和新版读回两个阶段单独计数。

两轮 API 35 测试均在系统验证界面取消一次，确认未写入密码库文件，再以临时锁屏 PIN 重试保存，用独立的密码库实例解锁并读回合成账号和密码。更新密码后，测试再次锁定并解锁密码库，确认读回更新后的密码。另检查来源匹配、填入、系统自动填充，以及密文损坏或密钥丢失时能否保留原文件。厂商的指纹或人脸识别未经过真机测试。

<details>
<summary>查看动画、键盘与安装包的验收范围</summary>

欢迎页按显示尺寸解码图标，切换步骤时复用文字布局。指针、罗盘和文字各自就位后，对应图层停止随开场时钟刷新。仪器测试在 201 个进度点检查说明文字的交接，在 API 35 的前进和中途返回样本中检查选色卡的可见范围。

引导回归检查完整宽度布局、唯一非空的无障碍文案与透明文字层的按钮触摸。切换起点、首采样与快速两次返回均有逐帧断言，快速返回使用语义操作。暂停 Compose 测试时钟时，重播恢复与连续点击检查在每次相关真实触摸后推进一个受控帧再读取语义。逐帧截图使用受控测试时间。

API 35 另按正常速度记录冷启动与同进程重播。有效重播要求系统报告 `WARM`、进程不变、窗口重建，并在 Rab 窗口确认欢迎标题。至少要采到两帧，其中一帧须为普通绘制帧。样本是否有效见 `welcome-replay-check.txt`。

0.2.109 在云端 API 35 模拟器上使用 Lavapipe 软件渲染。系统将冷启动的 4 个已完成帧和重播的 9 个已完成帧全部判为卡顿。冷启动另有 1 帧缺少完成时间，未计入耗时统计。截图和模拟器绘帧结果均不代表真机帧率。

有动画验收在键盘仍有正高度且正在收起时实际请求网页输入，检查系统接受请求及最终网页布局，并保留平台回调的完整高度采样。平台在取消或重新启动 IME 动画时可能报告零高度。本项不承诺平台的无缝反转动画。常规验收与无动画复测各检查生产共用键盘归属函数的 16 种输入组合，并保留普通输入、取消和返回布局检查。云端使用 x86_64 模拟器，ARM64 包已进行内容、签名和 16 KB 对齐核对，尚未进行 ARM64 真机测试。模拟器结果不能代表厂商语音、相机或真机帧率。

</details>

参阅[本版引导与密码保存审计](docs/audits/onboarding-motion.md)、[密码库与脚本早期审计](docs/audits/vault-userscripts-size.md)、[完整使用指南]({guide})与[GitHub Actions]({WEB}/actions?query=branch%3Afeat%2Fsafari-ui)。页面菜单等交互参考 [Mochi Compose](https://github.com/feice11/mochi-compose/tree/7f70c868ae0a85062b622bec7ca147b8de1c23d2)，使用项目现有 Compose 组件实现。
'''
        assert not any(value in text for value in ('C:/', 'D:/', 'Administrator', '@VERSION@'))
        payload['README.md'] = text.encode('utf8')
        target_entries = dict(old_entries)
        records = []
        for path, raw in payload.items():
            assert path == 'README.md' or path in DOCS or path.startswith(screenshots + '/')
            assert not path.startswith(('android-app/', 'rust/', '.github/'))
            output = folder / path
            output.parent.mkdir(parents=True, exist_ok=True)
            output.write_bytes(raw)
            sha = object_sha('blob', raw)
            target_entries[path] = {'mode': '100644', 'sha': sha, 'type': 'blob'}
            records.append({'path': path, 'sha': sha, 'sha256': digest(raw), 'size': len(raw)})
        for path in old_entries:
            if path.startswith('docs/screenshots/'):
                assert old_entries[path] == target_entries[path]
        assert old_entries['docs/audits/vault-userscripts-size.md'] == target_entries['docs/audits/vault-userscripts-size.md']
        save(plan_path, {'build_run': build_run, 'upgrade_run': upgrade_run, 'version': version,
                         'revision': revision, 'base': expected_main, 'base_tree': old_commit['tree']['sha'],
                         'target_tree': tree_sha(target_entries), 'files': records, 'description': DESCRIPTION})
        print('Prepared documentation-only homepage', plan_path, 'files', len(records))
        return

    plan = read(plan_path)
    assert (plan['build_run'], plan['upgrade_run'], plan['version'], plan['revision'], plan['base']) == (
        build_run, upgrade_run, version, revision, expected_main)
    assert plan['description'] == DESCRIPTION
    allowed = {'README.md', *DOCS, *(f'docs/screenshots/{tag}/{output}' for _, output, _ in SHOTS)}
    assert {item['path'] for item in plan['files']} == allowed
    for item in plan['files']:
        raw = (folder / item['path']).read_bytes()
        assert len(raw) == item['size'] and digest(raw) == item['sha256'] and object_sha('blob', raw) == item['sha']
    old_commit, old_entries = commit_tree(expected_main)
    assert old_commit['tree']['sha'] == plan['base_tree']
    target_entries = dict(old_entries)
    for item in plan['files']:
        target_entries[item['path']] = {'mode': '100644', 'sha': item['sha'], 'type': 'blob'}
    assert tree_sha(target_entries) == plan['target_tree']
    for path in old_entries:
        if path.startswith('docs/screenshots/'):
            assert old_entries[path] == target_entries[path]
    current = api('/git/ref/heads/main')['object']['sha']
    if mode == 'apply' and current == expected_main:
        entries = []
        for item in plan['files']:
            raw = (folder / item['path']).read_bytes()
            blob = api('/git/blobs', 'POST', {'encoding': 'base64', 'content': base64.b64encode(raw).decode('ascii')})
            assert blob['sha'] == item['sha']
            entries.append({'path': item['path'], 'mode': '100644', 'type': 'blob', 'sha': item['sha']})
        tree = api('/git/trees', 'POST', {'base_tree': plan['base_tree'], 'tree': entries})
        assert tree['sha'] == plan['target_tree']
        commit = api('/git/commits', 'POST', {'message': f'docs: update Rab {version} homepage and verified screenshots [skip ci]',
                     'tree': tree['sha'], 'parents': [expected_main]})
        assert commit['tree']['sha'] == plan['target_tree']
        assert [item['sha'] for item in commit['parents']] == [expected_main]
        assert api('/git/ref/heads/main')['object']['sha'] == expected_main
        result = api('/git/refs/heads/main', 'PATCH', {'sha': commit['sha'], 'force': False})
        assert result['object']['sha'] == commit['sha']
        current = commit['sha']
    actual_commit, actual_entries = commit_tree(current)
    assert actual_commit['tree']['sha'] == plan['target_tree']
    assert [item['sha'] for item in actual_commit['parents']] == [expected_main]
    assert '[skip ci]' in actual_commit['message']
    assert actual_entries == target_entries
    if mode == 'apply':
        result = api('', 'PATCH', {'description': DESCRIPTION})
        assert result['description'] == DESCRIPTION
    assert api('')['description'] == DESCRIPTION
    assert api('/git/ref/heads/main')['object']['sha'] == current
    assert api('/releases/latest')['id'] == release['id']
    save(folder / 'verified.json', {'main': current, 'base': expected_main, 'tree': plan['target_tree'],
                                  'release': release['html_url'], 'version': version, 'revision': revision,
                                  'description': DESCRIPTION, 'files': plan['files'], 'mode': mode})
    print('Verified homepage, all file hashes, preserved screenshots and About', current)


if __name__ == '__main__':
    main()
