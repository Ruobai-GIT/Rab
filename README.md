# Rab

Rab 是一款面向 Android 10 及以上系统的浏览器。上滑底部地址栏或双指捏拢网页即可查看标签，在卡片上双指张开可回到网页。界面使用 Jetpack Compose，网页由系统 WebView 渲染，Rust 负责标签状态、地址解析和本地存储。

**[下载 Rab 0.2.112](https://github.com/Ruobai-GIT/Rab/releases/tag/v0.2.112)**　·　[完整使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.112/README.md)　·　[开发分支](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)　·　[全部版本](https://github.com/Ruobai-GIT/Rab/releases)

<p align="center">
  <img src="docs/screenshots/v0.2.109/welcome.png" width="30%" alt="欢迎引导与玻璃罗盘">
  <img src="docs/screenshots/v0.2.109/menu.png" width="30%" alt="从按钮位置展开的玻璃菜单">
  <img src="docs/screenshots/v0.2.109/more.png" width="30%" alt="更多功能与主题入口">
</p>
<p align="center">
  <img src="docs/screenshots/v0.2.109/downloads.png" width="30%" alt="多线程下载进度">
  <img src="docs/screenshots/v0.2.109/plugins.png" width="30%" alt="规则插件与用户脚本">
  <img src="docs/screenshots/v0.2.109/tabs.png" width="30%" alt="深色模式标签总览">
</p>

以下截图保留自 0.2.109，在 GitHub Actions 的 Android 15 模拟器中采集，依次为欢迎引导、页面菜单、更多功能、下载、插件和深色标签总览。静态截图不表示真机动画帧率。

## 安装与更新

| 安装包 | 下载体积 | 校验文件 |
| --- | --- | --- |
| [ARM64 手机包](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.112/Rab-0.2.112-arm64-release.apk) | 10.36 MiB · 10,860,152 字节 | [SHA-256](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.112/Rab-0.2.112-arm64-release.apk.sha256) |
| [通用包 · ARM64 / x86_64](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.112/Rab-0.2.112-release.apk) | 12.60 MiB · 13,213,356 字节 | [SHA-256](https://github.com/Ruobai-GIT/Rab/releases/download/v0.2.112/Rab-0.2.112-release.apk.sha256) |

ARM64 手机可选择手机包。x86_64 设备和模拟器请使用通用包。两个安装包使用相同代码、资源、包名、版本和签名。包名沿用 <code>dev.m0browser</code>，同签名旧版可以直接覆盖更新。若系统提示签名冲突或版本过低，请保留原应用与数据，先核对安装包。

<details>
<summary>查看安装包 SHA-256</summary>

```text
b48b7ccd9412f3060b1d6e6d8e7903974ecf85e4af00d1a64baf1cdd8876bf5c  Rab-0.2.112-arm64-release.apk
568b1813603a22005bb642489c6514f0cf0709c439e5ebca571e51279618e8de  Rab-0.2.112-release.apk
```

</details>

## 本版更新

### 标签手势与底栏玻璃

浏览底栏与标签总览共用一条运动路径，玻璃外壳连续交接。修复动画中按返回后旧目标继续前冲一帧的问题，中途返回与再次捏合会从当前显示的位置和速度接续。双指张开未选中的卡片时，底栏玻璃随手势保留，松手确认前隐藏原网页和地址；取消或按返回会回到总览。起始页顶部四个栏目继续在原位切换。

详见[标签手势与底栏审计](https://github.com/Ruobai-GIT/Rab/blob/v0.2.112/docs/audits/tab-motion.md)。

### 保存账号密码

Android 11 及以上保存时会直接请求**锁屏 PIN、图案或密码**，避免指纹或人脸验证通过后，密码库密钥仍处于锁定状态。Android 10 沿用系统确认界面。沿用 0.2.102 的密钥别名、密钥参数和密文格式。在一台单独的 Android 15 模拟器上，测试用 0.2.102 正式版写入合成账号，覆盖安装本版通用包后，用临时锁屏 PIN 重新验证，成功读回原网站、账号和密码。升级前后应用 UID、完整密文和记录标识一致。

取消验证后，只要保存提示仍有效、网页来源未变，就可以再次点“保存”。如果验证未完成，窗口会提示“尚未保存”。点“暂不保存”会关闭提示，已有记录保持不变。Rab 会在写入后重新打开文件，核对完整密文，再提示保存成功。想查看已保存的账号，请打开**页面菜单 → 更多 → 账号与密码 → 解锁密码库**。

### 欢迎引导

视角轻轻跟随紫色指针，再回到罗盘中央。指针沿表盘减速，落进 Rab 的字母 R。开场约 1.76 秒，约 1.49 秒后就能点“继续”。已安装 Rab 的用户可以在 **页面菜单 → 更多 → 查看欢迎引导** 重播动画，原有标签页会保留。

切换步骤时，标题、说明和按钮文字错开淡出和淡入，减轻重影。选色卡整张浮现，边缘保留圆角高光，去掉透过玻璃的矩形阴影。短屏可以滚动查看。中途点返回，文字和“暂不设置”会从当前位置退回。界面重建后继续播放，关闭系统动画时直接显示完整页面。

### 下载体积

相较 0.2.85 的 26,795,608 字节，通用包下载体积减少 50.69%，ARM64 包减少 59.47%。安装时会解压 DEX，下载缩减比例不等于安装后占用的减少比例。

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

密码库在解锁 30 秒后、切到后台或切换标签时锁定。敏感界面禁止系统截图。密码库没有云同步、导出和恢复口令，卸载应用或系统重置密钥会失去访问能力。来源匹配、身份认证及失败保留策略见[使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.112/README.md#账号与密码)。

用户脚本是油猴兼容子集，未集成官方 Tampermonkey，不支持完整 GM API、外部依赖、自动更新或 Chrome 扩展。脚本在网页环境执行，可以读取网页和你输入、填入的账号密码。请只授权已审查的可信脚本。脚本没有 Android 接口，也无法直接读取 Rab 加密密码库。

普通标签与历史保存在本机。无痕标签停用插件、用户脚本及网页密码填入，需要系统 WebView 支持独立配置。关闭同一会话最后一个无痕标签后提交清理，已保存到系统下载目录的文件仍会保留。[了解隐私与权限](https://github.com/Ruobai-GIT/Rab/blob/v0.2.112/README.md#隐私和权限)

## 源码与验收

本版源码见 [v0.2.112](https://github.com/Ruobai-GIT/Rab/tree/v0.2.112)，日常开发在 [feat/safari-ui](https://github.com/Ruobai-GIT/Rab/tree/feat/safari-ui)。默认分支 main 的应用代码继续保留[早期技术验证基线](https://github.com/Ruobai-GIT/Rab/blob/61969b8b71216eb6c8f43d07cea7f224fb713150/README.md)，本次主页同步仅更新 README。需要构建当前应用时请使用发布标签或开发分支。

[构建与有动画回归](https://github.com/Ruobai-GIT/Rab/actions/runs/52965307987)与[无动画及覆盖升级复测](https://github.com/Ruobai-GIT/Rab/actions/runs/52966525806)均来自修订 <code>a77e1767266bd096f363fcc6c6a17aaa7b621a29</code>。全部应用构建和 Android 验收在 GitHub Actions 完成。0.2.112 在 API 29、35、36 开启动画和关闭动画时各通过 376 次仪器测试，共 752 次，API 36 使用 16 KB 页。另有 Rust 工作区测试与 Clippy 检查通过。API 35 从 0.2.85 覆盖升级并核对 UID、普通 Cookie 和无痕隔离；另从 0.2.102 完成独立密码库覆盖升级测试，旧版写入和新版读回两个阶段单独计数。

两轮 API 35 测试均在系统验证界面取消一次，确认未写入密码库文件，再以临时锁屏 PIN 重试保存，用独立的密码库实例解锁并读回合成账号和密码。更新密码后，测试再次锁定并解锁密码库，确认读回更新后的密码。另检查来源匹配、填入、系统自动填充，以及密文损坏或密钥丢失时能否保留原文件。厂商的指纹或人脸识别未经过真机测试。

<details>
<summary>查看动画、键盘与安装包的验收范围</summary>

0.2.112 另逐帧核对双向底栏胶囊几何、透明度交接、中间帧操作隔离和返回反转。六个 API / 动画环境共检查 18 条张开未选中卡片的记录，底栏几何最大误差为 0 px。截图与几何采样使用受控 Compose 测试时钟；云端 x86_64 模拟器采用软件渲染，本版未测 ARM64 真机帧率。

欢迎页按显示尺寸解码图标，切换步骤时复用文字布局。指针、罗盘和文字各自就位后，对应图层停止随开场时钟刷新。仪器测试在 201 个进度点检查说明文字的交接，在 API 35 的前进和中途返回样本中检查选色卡的可见范围。

引导回归检查完整宽度布局、唯一非空的无障碍文案与透明文字层的按钮触摸。切换起点、首采样与快速两次返回均有逐帧断言，快速返回使用语义操作。暂停 Compose 测试时钟时，重播恢复与连续点击检查在每次相关真实触摸后推进一个受控帧再读取语义。逐帧截图使用受控测试时间。

API 35 另按正常速度记录冷启动与同进程重播。有效重播要求系统报告 `WARM`、进程不变、窗口重建，并在 Rab 窗口确认欢迎标题。至少要采到两帧，其中一帧须为普通绘制帧。样本是否有效见 `welcome-replay-check.txt`。

0.2.109 在云端 API 35 模拟器上使用 Lavapipe 软件渲染。系统将冷启动的 4 个已完成帧和重播的 9 个已完成帧全部判为卡顿。冷启动另有 1 帧缺少完成时间，未计入耗时统计。截图和模拟器绘帧结果均不代表真机帧率。

有动画验收在键盘仍有正高度且正在收起时实际请求网页输入，检查系统接受请求及最终网页布局，并保留平台回调的完整高度采样。平台在取消或重新启动 IME 动画时可能报告零高度。本项不承诺平台的无缝反转动画。常规验收与无动画复测各检查生产共用键盘归属函数的 16 种输入组合，并保留普通输入、取消和返回布局检查。云端使用 x86_64 模拟器，ARM64 包已进行内容、签名和 16 KB 对齐核对，尚未进行 ARM64 真机测试。模拟器结果不能代表厂商语音、相机或真机帧率。

</details>

参阅[引导与密码保存审计](docs/audits/onboarding-motion.md)、[密码库与脚本早期审计](docs/audits/vault-userscripts-size.md)、[完整使用指南](https://github.com/Ruobai-GIT/Rab/blob/v0.2.112/README.md)与[GitHub Actions](https://github.com/Ruobai-GIT/Rab/actions?query=branch%3Afeat%2Fsafari-ui)。页面菜单等交互参考 [Mochi Compose](https://github.com/feice11/mochi-compose/tree/7f70c868ae0a85062b622bec7ca147b8de1c23d2)，使用项目现有 Compose 组件实现。
