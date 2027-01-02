"""Use existing evidence validators and render notes for the tab motion change."""
from pathlib import Path
import importlib.util
import json
import sys

BASE = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location('evidence_release', BASE / 'prepare-onboarding-release.py')
evidence = importlib.util.module_from_spec(spec)
spec.loader.exec_module(evidence)

WITHHELD_VERSIONS = {'0.2.110', '0.2.111', '0.2.120', '0.2.121'}
WITHHELD_REVISIONS = {'2ab61b101adadc18a02ea34c8aa44d5e45f41ab4',
                      '1b93cdaf9d781b66bbfcc0ab5b59849e2326b34e',
                      '7699422f47c531e80c2c68c2a946c41e2a5cb3b2'}

def verify_release_candidate(build_run, revision):
    assert build_run.isdigit()
    package = json.loads((BASE / build_run / 'package-check.json').read_text('utf-8-sig'))
    build = package['build']
    assert build['commit'] == revision and build['run'] == int(build_run), 'Package candidate differs'
    if build['version'] in WITHHELD_VERSIONS or revision in WITHHELD_REVISIONS:
        raise ValueError('This build was withheld and cannot be published. Use the corrected candidate.')
    return build

def verify_motion_evidence(build_run, upgrade_run, revision):
    assert build_run.isdigit() and upgrade_run.isdigit() and build_run != upgrade_run
    verify_release_candidate(build_run, revision)
    checker_spec = importlib.util.spec_from_file_location('motion_csv_evidence', BASE / 'check-overview-chrome.py')
    checker = importlib.util.module_from_spec(checker_spec)
    checker_spec.loader.exec_module(checker)
    landing_spec = importlib.util.spec_from_file_location('portrait_landing_evidence', BASE / 'check-portrait-landing.py')
    landing = importlib.util.module_from_spec(landing_spec)
    landing_spec.loader.exec_module(landing)
    reports = {}
    for run_id, animated in ((build_run, True), (upgrade_run, False)):
        path = BASE / run_id / 'overview-chrome-check.json'
        report = json.loads(path.read_text('utf-8-sig'))
        assert type(report['run']) is int and report['run'] == int(run_id)
        assert report['revision'] == revision and report['result'] == 'PASS'
        assert set(report['suites']) == {'29', '35', '36'}
        assert all(suite['animated'] is animated for suite in report['suites'].values())
        assert all(suite['otherCard']['rows'] == 3 for suite in report['suites'].values())
        assert set(report['suites']['35']['otherCard']['screenshots']) == set(checker.OTHER_CARD_PNGS)
        # Re-read the bound artifacts and raw CSV rather than trusting a cached PASS.
        checker.inspect(run_id, require_other_card=True)
        assert json.loads(path.read_text('utf-8-sig')) == report
        landing_path = BASE / run_id / landing.REPORT
        landing_report = json.loads(landing_path.read_text('utf-8-sig'))
        assert type(landing_report['run']) is int and landing_report['run'] == int(run_id)
        assert landing_report['schema'] == landing.SCHEMA
        assert landing_report['revision'] == revision and landing_report['result'] == 'PASS'
        assert set(landing_report['suites']) == {'29', '35', '36'}
        assert all(suite['animated'] is animated for suite in landing_report['suites'].values())
        assert 'landing' in landing_report['suites']['35']
        if animated:
            assert 'referenceLanding' in landing_report['suites']['35']
        # A cached PASS cannot replace the selected ZIP, raw visible/tile columns,
        # reference sequence or workflow binding. Recompute without rewriting it.
        assert landing.inspect(run_id, revision, write=False, quiet=True) == landing_report
        reports[run_id] = report
    return reports

def render(package, primary, upgrade, revision, build_run, upgrade_run):
    build = package['build']
    version = build['version']
    web = evidence.WEB
    rows, checksums = [], []
    for key, label, suffix in (('arm64', 'ARM64 手机包', 'arm64-release'),
                               ('build', '通用包', 'release')):
        item = package[key]
        name = f'Rab-{version}-{suffix}.apk'
        rows.append(f"| {label} | `{name}` | {item['size']:,} |")
        checksums.append(item['sha256'] + '  ' + name)
    tests = '\n'.join(f"| API {api} | {primary['suites'][api]['tests']} | {upgrade['suites'][api]['tests']} |"
                      for api in ('29', '35', '36'))
    verify_motion_evidence(build_run, upgrade_run, revision)
    return f"""# Rab {version}

本版继续对照参考录屏调整起始页顶部玻璃镜片与双指捏合进入标签总览的动画。

- 顶部镜片按住时浮起，下缘可以超出固定轨道。镜片经过图标时只对片内部分作局部变形，片外部分保持原形。
- 拖动镜片时下方保留原栏目，松手后内容在原位淡换。保留拖出取消、固定点击区域、无障碍语义及各栏目滚动位置。
- 双指捏合可保持小于最终卡片的悬浮预览；松手确认后从当前位置连续放大并落入对应卡片，取消时沿手势路径回页。
- 竖屏终卡的页面预览保持当前页面的宽高比，标题独立占高。活页保持单层不透明内容到停靠，局部卡片使用实际可见裁剪边界落位。
- 当前普通起始页的终卡复用内存中记录的实际背景与内容，保留常访问、最近访问、当前栏目、滚动位置和字体缩放，避免落位终点换成内容不全的缩略图。离开页面、导航或切换标签时释放记录层；无痕页不创建记录层，不写入磁盘。
- 拖动排序在新卡片顺序完成组合后再按原数值固定网格视口，避免邻卡补位时整行跳动；跨行拖动回归保留原手势与位置断言。
- 保留原有连续底栏玻璃、动画途中返回、回弹再接、指定卡片张开、网页原生缩放、卡片排序、普通与无痕隔离、旋转恢复及原网页实例。关闭系统动画时直接到达终态。

## 安装

Android 10 及以上可用。一加等 ARM64 手机可选 ARM64 包，x86_64 模拟器使用通用包。包名仍为 `dev.m0browser`，沿用原签名，可以覆盖更新并保留数据。遇到签名或版本冲突请保留原应用，不要卸载清除数据。

| 变体 | 文件 | 字节 |
| --- | --- | ---: |
{chr(10).join(rows)}

```text
{chr(10).join(checksums)}
```

两个包保持相同版本、代码与资源，均已核对原签名、ABI 和 16 KB 对齐。这里衡量的是 APK 下载大小。

## GitHub Actions 验收

修订 `{revision}`。

- [构建与有动画回归 {build_run}]({web}/actions/runs/{build_run})
- [无动画与覆盖升级复测 {upgrade_run}]({web}/actions/runs/{upgrade_run})

| 环境 | 有动画测试次数 | 无动画测试次数 |
| --- | ---: | ---: |
{tests}
| 合计 | {primary['tests']} | {upgrade['tests']} |

两轮共 {primary['tests'] + upgrade['tests']} 次仪器测试通过，另有 Rust 工作区测试与 Clippy 通过。两轮均覆盖 API 29、35、36，API 36 使用 16 KB 页。底栏逐帧采样检查双向胶囊几何、透明度交接和中间帧操作隔离，记录在 `motion-overview-chrome.csv`。反转测试保留原 WebView、标签标识和导航序号的核对。

每个 API 的 SafariUiTest 均按本修订源码逐一核对 33 项 UI 测试。其中新增 1 项内容交接像素回归，覆盖首页滚动后捏合、历史栏目滚动后点标签按钮进入总览，对比原页面与终卡；有动画时另对比最后活页接触帧与终卡，无动画时只核对终态内容。

API 35 的页面落位记录包含实际可见边界与完整卡片几何。有动画轮另核对深色起始页的参考动作，检查小预览宽度、零时释放连续性、放大过程、终卡页面比例和交接前可见四边接触；无动画轮核对有效几何及终态。发布门禁重新读取同修订成功运行的已选工件与原始 CSV，截图仍须逐帧视觉复核。

API 35 在干净模拟器从 0.2.85 覆盖升级，UID 与普通 Cookie 保留。另在独立模拟器从 0.2.102 正式版写入合成账号，覆盖安装本版后重新验证并解密读回，UID、完整密文与记录标识保持一致。密码库继续使用 Android Keystore 和 AES-256-GCM，原密钥参数与存储格式保持不变。Android 11 及以上保存时仍使用系统锁屏 PIN、图案或密码。

所有应用构建和 Android 验收均在 GitHub Actions 运行，没有操作用户手机。逐帧几何和截图使用受控 Compose 测试时钟。非默认字体缩放未做专项回归。云端 x86_64 模拟器采用软件渲染，结果不能代表 ARM64 真机帧率、厂商语音或相机效果。本版未做实体设备流畅度测试。

参阅[标签手势与底栏审计]({web}/blob/{revision}/docs/audits/tab-motion.md)及[完整使用说明]({web}/blob/{revision}/README.md)。
"""

if __name__ == '__main__':
    evidence.render = render
    evidence.main()
